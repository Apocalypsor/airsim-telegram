import { fetchCall } from "@page/hooks/use-calls-query";
import { api, isUncertain, unwrap } from "@page/lib/api";
import { backoff } from "@page/lib/backoff";
import { keys, putCall } from "@page/lib/cache";
import type { LiveSocket } from "@page/lib/live-socket";
import { telegram } from "@page/lib/telegram";
import {
  type AudioHealth,
  CallAudio,
} from "@page/modules/calls/audio/call-audio";
import {
  MicrophoneError,
  type MicrophoneProblem,
} from "@page/modules/calls/audio/microphone";
import type { Call, CallOutcome, MediaState, ServerEvent } from "@server/types";
import type { QueryClient } from "@tanstack/react-query";
import { toast } from "sonner";

export interface DialRequest {
  phoneId: string;
  number: string;
  name: string;
  simId?: string;
  /** Shown until the server's own record arrives. */
  sim: string;
}

/**
 * - `microphone`: waiting for permission; nothing has been sent
 * - `connecting`: the request is on its way
 * - `joined`: this page carries the sound
 * - `taken`: another page carries the sound now
 */
export type CallStep = "microphone" | "connecting" | "joined" | "taken";

export interface CallState {
  /** The call this page is responsible for, or last was. */
  id: string | null;
  step: CallStep | null;
  media: MediaState;
  muted: boolean;
  /** Null when there is nothing to switch. */
  speaker: boolean | null;
  health: AudioHealth;
  /** Why the last attempt to answer or dial did not work. */
  notice: string | null;
  problem: MicrophoneProblem | null;
}

type Action =
  | { type: "dial"; request: DialRequest }
  | { type: "answer" }
  | { type: "join" };

/** One attempt to carry a call. Replaced, never reused. */
interface Session {
  id: string;
  action: Action;
  audio: CallAudio;
  /** The server knows that this page wants the call. */
  requested: boolean;
  heardAt: number;
}

const IDLE: CallState = {
  id: null,
  step: null,
  media: "waiting",
  muted: false,
  speaker: null,
  health: "starting",
  notice: null,
  problem: null,
};

const DIAL_ATTEMPTS = 5;
/** The phone streams constantly, so this long without sound is a dead line. */
const STALLED_MS = 5000;

/**
 * Everything this page does with calls. Lives outside React, because a call
 * must survive moving between screens.
 */
export class CallController {
  private state = IDLE;
  private session: Session | null = null;
  private last: { id: string; action: Action } | null = null;
  /** Hang-ups the server has not confirmed; repeated after reconnecting. */
  private readonly hungUp = new Set<string>();
  private readonly listeners = new Set<() => void>();

  constructor(
    private readonly socket: LiveSocket,
    private readonly client: QueryClient,
  ) {
    setInterval(() => this.watchConnection(), 1000);
    socket.subscribe(() => {
      if (socket.status === "unauthorized") this.release();
    });
  }

  /** For `useSyncExternalStore`. */
  readonly subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };
  readonly getState = () => this.state;

  /** False once the user hung up, even if the server has not heard of it. */
  isLive = (call: Call) => call.phase !== "ended" && !this.hungUp.has(call.id);

  // Started by a tap. Nothing may be awaited before `begin`.

  /** Returns the ID of the new call, or null while another one is going on. */
  dial(request: DialRequest): string | null {
    if (this.session) return null;

    const id = crypto.randomUUID();
    this.begin(id, { type: "dial", request });
    this.client.setQueryData<Call>(keys.call(id), {
      id,
      phoneId: request.phoneId,
      direction: "out",
      number: request.number,
      name: request.name,
      sim: request.sim,
      phase: "dialing",
      answeredOn: "app",
      outcome: null,
      error: null,
      at: Date.now(),
      answeredAt: null,
      endedAt: null,
    });
    return id;
  }

  answer(id: string) {
    if (this.isFree(id)) this.begin(id, { type: "answer" });
  }

  /** Brings the sound of a call that is already going on to this page. */
  join(id: string) {
    if (this.isFree(id)) this.begin(id, { type: "join" });
  }

  /** Repeats what could not start because of the microphone. */
  retry() {
    if (!this.session && this.last) this.begin(this.last.id, this.last.action);
  }

  /** Brings back sound that the system has interrupted. */
  restoreAudio() {
    void this.session?.audio.restart();
  }

  // Everything else

  hangUp(id: string) {
    const session = this.session?.id === id ? this.session : null;
    // A dial that was never requested does not exist for the server.
    const unknown = session?.action.type === "dial" && !session.requested;

    this.release();
    this.patch(IDLE);
    this.markEnded(id);
    if (unknown) return;

    this.hungUp.add(id);
    this.socket.send({ type: "call.hangup", id });
  }

  toggleMute() {
    const muted = !this.state.muted;
    this.session?.audio.setMuted(muted);
    this.patch({ muted });
  }

  async toggleSpeaker() {
    const output = this.session?.audio.output;
    if (!output) return;
    if (!(await output.setSpeaker(!output.speaker)))
      toast.error("没能切换声音输出");
    this.patch({ speaker: output.speaker });
  }

  pressKey(digit: string) {
    if (!this.session) return;
    this.session.audio.playKey(digit);
    if (!this.socket.send({ type: "call.dtmf", id: this.session.id, digit }))
      toast.error("正在重新连接，按键没有发送");
  }

  handleAudio(frames: ArrayBuffer) {
    if (!this.session) return;
    this.session.heardAt = Date.now();
    this.session.audio.play(frames);
  }

  handleEvent(event: ServerEvent) {
    switch (event.type) {
      case "ready":
        for (const id of this.hungUp)
          this.socket.send({ type: "call.hangup", id });
        if (this.session?.requested) this.claim(this.session);
        break;
      case "call":
        this.handleCall(event.call);
        break;
      case "call.media":
        if (this.session?.id !== event.id) return;
        this.session.heardAt = Date.now();
        this.patch({ step: "joined", media: event.state });
        break;
      case "call.taken":
        if (this.session?.id !== event.id) return;
        this.release();
        this.patch({ ...IDLE, id: event.id, step: "taken" });
        break;
      case "call.error":
        void this.handleError(event.id, event.message);
        break;
    }
  }

  /** One call at a time; a second tap for the same call is just ignored. */
  private isFree(id: string) {
    if (this.session && this.session.id !== id)
      toast.error("请先挂断现在的通话");
    return !this.session;
  }

  private begin(id: string, action: Action) {
    const session: Session = {
      id,
      action,
      requested: false,
      heardAt: Date.now(),
      audio: new CallAudio({
        onFrame: (frame) => {
          if (this.session === session) this.socket.sendAudio(frame);
        },
        onHealth: (health) => {
          if (this.session === session) this.patch({ health });
        },
      }),
    };
    this.session = session;
    this.last = { id, action };
    this.patch({ ...IDLE, id, step: "microphone" });
    void this.run(session);
  }

  private async run(session: Session) {
    const { id, action, audio } = session;

    try {
      await audio.ready;
    } catch (error) {
      if (this.session !== session) return;
      this.release();
      this.patch({
        ...IDLE,
        id,
        problem:
          error instanceof MicrophoneError ? error.problem : "unsupported",
      });
      telegram.feedback("error");
      return;
    }

    // Hung up while the permission question was open.
    if (this.session !== session) return;

    session.requested = true;
    this.patch({ step: "connecting" });
    void audio.output.detect().then((available) => {
      if (available && this.session === session)
        this.patch({ speaker: audio.output.speaker });
    });

    if (action.type === "dial" && !(await this.place(session, action.request)))
      return;
    this.claim(session);
  }

  /** Asks the server to dial until it is known whether it did. */
  private async place(session: Session, request: DialRequest) {
    const { id } = session;
    const { phoneId, number, simId } = request;

    for (let attempt = 0; ; attempt++) {
      try {
        const call = unwrap(
          await api.calls.post({
            id,
            phoneId,
            number,
            ...(simId ? { simId } : {}),
          }),
        );
        if (this.session === session) {
          putCall(this.client, call);
          return true;
        }
        // Hung up in the meantime, possibly before the server knew the call.
        this.socket.send({ type: "call.hangup", id });
        return false;
      } catch (error) {
        if (!isUncertain(error)) {
          this.hungUp.delete(id);
          if (this.session === session) this.fail(id, (error as Error).message);
          return false;
        }

        if (this.session !== session || attempt + 1 >= DIAL_ATTEMPTS) {
          // It may have been placed after all.
          if (this.session === session) {
            this.hungUp.add(id);
            this.fail(id, "连不上服务器，不确定有没有拨出，请看一下手机");
          }
          this.socket.send({ type: "call.hangup", id });
          return false;
        }

        await new Promise((resolve) => setTimeout(resolve, backoff(attempt)));
        if (this.session !== session) return false;
      }
    }
  }

  /** Tells the server that the sound belongs here. Safe to repeat. */
  private claim({ id, action }: Session) {
    this.socket.send({
      type: action.type === "answer" ? "call.answer" : "call.join",
      id,
    });
  }

  private handleCall(call: Call) {
    if (call.phase === "ended") {
      this.hungUp.delete(call.id);
      if (this.session?.id !== call.id) return;
      this.release();
      this.patch(IDLE);
      if (call.outcome !== "completed") telegram.feedback("warning");
      return;
    }

    if (this.session?.id !== call.id || call.phase !== "active") return;
    if (call.answeredOn === "phone") this.abandon(call.id, "已在手机上接听");
    else telegram.feedback("success");
  }

  private async handleError(id: string, message: string) {
    const call = await fetchCall(id).catch(() => null);
    if (call) putCall(this.client, call);
    if (this.session?.id !== id) return;

    if (!call || call.phase === "ended") {
      this.release();
      this.patch(IDLE);
    } else if (call.phase === "ringing" || call.answeredOn !== "app")
      this.abandon(id, message);
    else toast.error(message);
  }

  /** The call goes on, but not here. */
  private abandon(id: string, notice: string) {
    this.release();
    this.patch({ ...IDLE, id, notice });
    telegram.feedback("warning");
  }

  private fail(id: string, error: string) {
    this.release();
    this.patch(IDLE);
    this.markEnded(id, error);
    telegram.feedback("error");
  }

  /** Shows the end at once; the server's own record replaces this. */
  private markEnded(id: string, error: string | null = null) {
    this.client.setQueryData<Call>(keys.call(id), (call) =>
      !call || call.phase === "ended"
        ? call
        : {
            ...call,
            phase: "ended",
            outcome: error ? "failed" : outcomeOf(call),
            error,
            endedAt: Date.now(),
          },
    );
  }

  /** A dead connection can look open for a long time; missing sound tells. */
  private watchConnection() {
    if (document.hidden || this.socket.status !== "open") return;
    if (!this.session || this.state.media !== "live") return;
    if (Date.now() - this.session.heardAt < STALLED_MS) return;

    this.session.heardAt = Date.now();
    this.socket.connect();
  }

  private release() {
    this.session?.audio.close();
    this.session = null;
  }

  private patch(change: Partial<CallState>) {
    this.state = { ...this.state, ...change };
    for (const listener of this.listeners) listener();
  }
}

const outcomeOf = ({ phase, direction }: Call): CallOutcome => {
  if (phase === "active") return "completed";
  return direction === "in" ? "rejected" : "unanswered";
};

import { backoff } from "@page/lib/backoff";
import { keys, type Pages, putCall } from "@page/lib/cache";
import type { LiveSocket } from "@page/lib/live-socket";
import { isMissing, isUncertain } from "@page/lib/request-error";
import type {
  AudioHealth,
  CallAudio,
} from "@page/modules/calls/audio/call-audio";
import {
  MicrophoneError,
  type MicrophoneProblem,
  ReloadRequired,
} from "@page/modules/calls/audio/microphone";
import type { Call, CallOutcome, MediaState, ServerEvent } from "@server/types";
import type { QueryClient } from "@tanstack/react-query";
import { toast } from "sonner";

export interface DialRequest {
  phoneId: string;
  number: string;
  simId?: string;
  /** Both are shown until the server's own record arrives. */
  sim: string;
  simNumber: string;
}

/** What the controller needs from the browser, Telegram and the server. */
export interface CallEnvironment {
  socket: LiveSocket;
  client: QueryClient;
  /** Opens microphone and loudspeaker. Called directly inside a tap. */
  openAudio: (options: ConstructorParameters<typeof CallAudio>[0]) => CallAudio;
  placeCall: (request: {
    id: string;
    phoneId: string;
    number: string;
    simId?: string;
  }) => Promise<Call>;
  fetchCall: (id: string) => Promise<Call>;
  /** Loads the page again, at a place where the user can repeat the action. */
  reload: (action: Action) => void;
  feedback: (kind: "success" | "warning" | "error") => void;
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
  /** What the user last asked for. */
  action: Action["type"] | null;
  media: MediaState;
  muted: boolean;
  /** Null when there is nothing to switch. */
  speaker: boolean | null;
  health: AudioHealth;
  /** Why the last attempt to answer or dial did not work. */
  notice: string | null;
  problem: MicrophoneProblem | null;
}

export type Action =
  | { type: "dial"; request: DialRequest }
  | { type: "answer" }
  | { type: "join" };

/** One attempt to carry a call. Replaced, never reused. */
interface Session {
  id: string;
  action: Action;
  audio: CallAudio;
  /** Something was sent, so the server may know about this. */
  requested: boolean;
  /** The server has the call, so its sound can be asked for. */
  placed: boolean;
  /** The server gave the sound to this page at least once. */
  joined: boolean;
  heardAt: number;
}

const IDLE: CallState = {
  id: null,
  step: null,
  action: null,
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
/** How long the server may take to confirm a hang-up, twice. */
const CONFIRM_MS = 1500;
/** A dial may still be on its way, so "no such call" is not final at once. */
const MISSING_CHECKS = 5;

interface HangUp {
  timer?: ReturnType<typeof setTimeout>;
  /** How often confirmation failed to come. */
  failures: number;
  missing: number;
}

/**
 * Everything this page does with calls. Lives outside React, because a call
 * must survive moving between screens.
 */
export class CallController {
  private state = IDLE;
  private session: Session | null = null;
  private last: { id: string; action: Action } | null = null;
  /** Hang-ups the server has not confirmed; repeated until it does. */
  private readonly hungUp = new Map<string, HangUp>();
  /** Answers that were reported as failed, but may still go through. */
  private readonly failedAnswers = new Set<string>();
  private readonly listeners = new Set<() => void>();

  private readonly socket: LiveSocket;
  private readonly client: QueryClient;

  constructor(private readonly environment: CallEnvironment) {
    const { socket, client } = environment;
    this.socket = socket;
    this.client = client;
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

  /**
   * The phone picked up after this page was told that it did not. Somebody is
   * on the line, and the server hangs up soon unless this page joins.
   */
  isWaiting = (call: Call) =>
    call.phase === "active" &&
    call.answeredOn === "app" &&
    this.isLive(call) &&
    this.failedAnswers.has(call.id);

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
      name: "",
      sim: request.sim,
      simNumber: request.simNumber,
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

    this.markEnded(id);
    if (!unknown) this.sendHangUp(id);

    // Rejecting a second call must not touch the one going on.
    if (this.session && !session) return this.patch({});
    this.release();
    this.patch(IDLE);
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

  /** Also works for a call whose sound is somewhere else. */
  pressKey(id: string, digit: string) {
    if (this.session?.id === id) this.session.audio.playKey(digit);
    if (!this.socket.send({ type: "call.dtmf", id, digit }))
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
        for (const id of this.hungUp.keys()) this.sendHangUp(id);
        if (this.session?.placed) this.claim(this.session);
        break;
      case "call":
        this.handleCall(event.call);
        break;
      case "call.media":
        if (this.session?.id !== event.id) return;
        this.session.heardAt = Date.now();
        this.session.joined = true;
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
      placed: false,
      joined: false,
      heardAt: Date.now(),
      audio: this.environment.openAudio({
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
    this.failedAnswers.delete(id);
    this.patch({ ...IDLE, id, step: "microphone", action: action.type });
    void this.run(session);
  }

  private async run(session: Session) {
    const { id, action, audio } = session;

    try {
      await audio.ready;
    } catch (error) {
      if (this.session !== session) return;
      this.release();
      if (error instanceof ReloadRequired)
        return this.environment.reload(action);
      this.patch({
        ...IDLE,
        id,
        action: action.type,
        problem:
          error instanceof MicrophoneError ? error.problem : "unsupported",
      });
      this.environment.feedback("error");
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
    session.placed = true;
    this.claim(session);
  }

  /** Asks the server to dial until it is known whether it did. */
  private async place(session: Session, request: DialRequest) {
    const { id } = session;
    const { phoneId, number, simId } = request;

    for (let attempt = 0; ; attempt++) {
      try {
        const call = await this.environment.placeCall({
          id,
          phoneId,
          number,
          ...(simId ? { simId } : {}),
        });
        if (this.session === session) {
          putCall(this.client, call);
          return true;
        }
        // Hung up in the meantime, possibly before the server knew the call.
        this.sendHangUp(id);
        return false;
      } catch (error) {
        if (!isUncertain(error)) {
          this.forgetHangUp(id);
          if (this.session === session) this.fail(id, (error as Error).message);
          return false;
        }

        if (this.session !== session || attempt + 1 >= DIAL_ATTEMPTS) {
          // It may have been placed after all.
          if (this.session === session)
            this.fail(id, "连不上服务器，不确定有没有拨出，请看一下手机");
          this.sendHangUp(id);
          return false;
        }

        await pause(backoff(attempt));
        if (this.session !== session) return false;
      }
    }
  }

  /**
   * Tells the server that the sound belongs here. Once it did, repeating this
   * after a reconnect must not win over a page the user has moved to since.
   */
  private claim({ id, action, joined }: Session) {
    this.socket.send({
      type: action.type === "answer" ? "call.answer" : "call.join",
      id,
      ...(joined ? { resume: true } : {}),
    });
  }

  /**
   * Repeats a hang-up until the server confirms it. A connection that died
   * unnoticed accepts everything, so without an answer it is replaced, and
   * `ready` sends the hang-up again.
   */
  private sendHangUp(id: string) {
    const hangUp = this.hungUp.get(id) ?? { failures: 0, missing: 0 };
    this.hungUp.set(id, hangUp);
    if (!this.socket.send({ type: "call.hangup", id }))
      if (this.socket.status === "waiting")
        // Too important to sit out the pause before the next attempt.
        this.socket.connect();
    this.expectConfirmation(id, hangUp);
  }

  private expectConfirmation(id: string, hangUp: HangUp) {
    clearTimeout(hangUp.timer);
    const timer = setTimeout(async () => {
      const call = await Promise.race([this.lookUp(id), pause(CONFIRM_MS)]);
      // Confirmed or sent again while waiting.
      if (this.hungUp.get(id) !== hangUp || hangUp.timer !== timer) return;
      if (this.socket.status === "unauthorized") return;

      const isOver =
        call === null
          ? ++hangUp.missing >= MISSING_CHECKS
          : call?.phase === "ended" ||
            // Somebody is talking on the phone itself by now.
            (call?.phase === "active" && call.answeredOn === "phone");
      if (isOver) {
        this.forgetHangUp(id);
        if (call) putCall(this.client, call);
        return this.patch({});
      }

      if (call !== null && ++hangUp.failures === 2)
        toast.error("还没有确认挂断，正在重试。请看一下手机");
      this.expectConfirmation(id, hangUp);
      if (this.socket.status === "open") this.socket.connect();
    }, CONFIRM_MS);
    hangUp.timer = timer;
  }

  private forgetHangUp(id: string) {
    clearTimeout(this.hungUp.get(id)?.timer);
    this.hungUp.delete(id);
  }

  /** The call, null when the server has none, undefined when unreachable. */
  private lookUp(id: string): Promise<Call | null | undefined> {
    return this.environment
      .fetchCall(id)
      .catch((error) => (isMissing(error) ? null : undefined));
  }

  /** What this page believes about a call. */
  private known(id: string) {
    return (
      this.client.getQueryData<Call>(keys.call(id)) ??
      this.client
        .getQueryData<Pages<Call>>(keys.calls)
        ?.pages.flat()
        .find((call) => call.id === id)
    );
  }

  private handleCall(call: Call) {
    if (call.phase === "ended") {
      this.forgetHangUp(call.id);
      this.failedAnswers.delete(call.id);
      if (this.session?.id !== call.id) return;
      this.release();
      this.patch(IDLE);
      if (call.outcome !== "completed") this.environment.feedback("warning");
      return;
    }

    // The server does not end a call that was picked up on the phone itself.
    if (call.phase === "active" && call.answeredOn === "phone")
      this.forgetHangUp(call.id);

    if (this.session?.id !== call.id || call.phase !== "active") return;
    if (call.answeredOn === "phone") this.abandon(call.id, "已在手机上接听");
    else this.environment.feedback("success");
  }

  private async handleError(id: string, message: string) {
    const session = this.session?.id === id ? this.session : null;

    // Not answered. The phone may still pick up late, see `isWaiting`.
    if (session && this.known(id)?.phase === "ringing") {
      this.failedAnswers.add(id);
      this.abandon(id, message);
    }

    for (let attempt = 0; ; attempt++) {
      const call = await this.lookUp(id);
      if (call) putCall(this.client, call);
      if (!session || this.session !== session) return;

      if (call === null || call?.phase === "ended") {
        this.release();
        return this.patch(IDLE);
      }
      if (call && (call.phase === "ringing" || call.answeredOn === "phone"))
        return this.abandon(id, message);

      if (attempt === 0) toast.error(message);
      // Not knowing is no reason to drop a call, nor to keep the microphone
      // open for one that is over, so ask until there is an answer.
      if (call) return;
      await pause(backoff(attempt));
      if (this.session !== session) return;
    }
  }

  /** The call goes on, but not here. */
  private abandon(id: string, notice: string) {
    this.release();
    this.patch({ ...IDLE, id, notice });
    this.environment.feedback("warning");
  }

  private fail(id: string, error: string) {
    this.release();
    this.patch(IDLE);
    this.markEnded(id, error);
    this.environment.feedback("error");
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
    if (!this.session || this.state.media !== "live") return;
    if (Date.now() - this.session.heardAt < STALLED_MS) return;
    if (document.hidden || this.socket.status !== "open") return;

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

const pause = (milliseconds: number) =>
  new Promise<undefined>((resolve) =>
    setTimeout(() => resolve(undefined), milliseconds),
  );

const outcomeOf = ({ phase, direction }: Call): CallOutcome => {
  if (phase === "active") return "completed";
  return direction === "in" ? "rejected" : "unanswered";
};

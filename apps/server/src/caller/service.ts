import { randomUUID } from "node:crypto";
import type {
  CallerLink,
  CallerReport,
  EndReason,
  StartCaller,
  Trouble,
} from "@server/caller/protocol";
import type { CallService } from "@server/calls/service";
import type { AppClient } from "@server/calls/session";
import type { Events } from "@server/events";
import type { PhoneService } from "@server/phones/service";
import { callerTitle } from "@server/telegram/text";
import type { Call, ServerEvent } from "@server/types";
import { log, tag } from "@server/utils/log";

interface Ring {
  id: string;
  /** For the call service this is one more page that can carry the sound. */
  client: AppClient;
  accepted: boolean;
  /** Whether the owner's phone really rings. */
  rings: PromiseWithResolvers<boolean>;
  timer: Timer;
}

export const defaultCallerTiming = {
  /** The chat waits this long to learn whether it has to make a sound. */
  ringMs: 5_000,
  restartMs: 5_000,
  /** Also how long a new login can take to be noticed. */
  maxRestartMs: 5 * 60_000,
};

/** Calls the owner from the second Telegram account when a phone rings. */
export class CallerService {
  private link: CallerLink | null = null;
  private ready = false;
  private ring: Ring | null = null;
  private stopped = false;
  private pause: number;
  private restart?: Timer;
  private readonly told = new Set<Trouble>();

  constructor(
    private readonly calls: CallService,
    private readonly phones: PhoneService,
    private readonly events: Events,
    private readonly start: StartCaller,
    private readonly timing = defaultCallerTiming,
  ) {
    this.pause = timing.restartMs;
    events.on("call", (call) => this.follow(call));
    this.launch();
  }

  /**
   * Whether the owner's phone rings for this call, so that the chat need not
   * make a sound as well.
   */
  rings(id: string): Promise<boolean> {
    return this.ring?.id === id
      ? this.ring.rings.promise
      : Promise.resolve(false);
  }

  async stop() {
    this.stopped = true;
    clearTimeout(this.restart);
    clearTimeout(this.ring?.timer);
    this.ring?.rings.resolve(false);
    this.ring = null;
    await this.link?.stop();
  }

  private launch() {
    this.link = this.start((report) => {
      if (!this.stopped) this.handle(report);
    });
  }

  private follow(call: Call) {
    const { ring } = this;
    if (ring?.id === call.id) {
      const elsewhere = call.phase === "active" && !ring.accepted;
      if (call.phase === "ended" || elsewhere) this.hangUp(ring);
      return;
    }

    // One call at a time; the chat announces a second one.
    if (ring || !this.ready) return;
    if (call.direction === "in" && call.phase === "ringing") this.call(call);
  }

  private call(call: Call) {
    const { id } = call;
    const phone = this.phones.list().find(({ id }) => id === call.phoneId);
    const rings = Promise.withResolvers<boolean>();
    this.ring = {
      id,
      client: {
        page: randomUUID(),
        send: (event) => this.tell(id, event),
        sendAudio: (frame) => this.link?.send({ type: "audio", id, frame }),
      },
      accepted: false,
      rings,
      timer: setTimeout(() => rings.resolve(false), this.timing.ringMs),
    };
    this.link?.send({ type: "ring", id, ...callerTitle(call, phone) });
    log("caller_ring", { call: tag(id) });
  }

  private handle(report: CallerReport) {
    if (report.type === "ready") {
      this.ready = true;
      this.pause = this.timing.restartMs;
      this.told.clear();
      return log("caller_ready");
    }
    if (report.type === "trouble") return this.complain(report.trouble);
    if (report.type === "exit") return this.recover();

    const { ring } = this;
    if (ring?.id !== report.id) return;

    switch (report.type) {
      case "ringing":
        ring.rings.resolve(true);
        break;
      case "accepted":
        log("caller_accepted", { call: tag(ring.id) });
        ring.accepted = true;
        ring.rings.resolve(true);
        this.calls.answer(ring.client, ring.id, false);
        break;
      case "audio":
        this.calls.clientAudio(ring.client, report.frame);
        break;
      case "ended":
        this.finish(ring, report.reason);
        break;
    }
  }

  /** The Telegram call is over. Decides what that means for the real one. */
  private finish(ring: Ring, reason: EndReason) {
    this.forget(ring);
    log("caller_ended", { call: tag(ring.id), reason });

    if (reason === "declined" || reason === "finished") {
      this.calls.hangUp(ring.id);
      return;
    }
    if (!ring.accepted) return;

    this.calls.detachClient(ring.client);
    const call = this.calls.get(ring.id);
    if (call.phase !== "ended")
      this.events.emit(
        "callerFailed",
        call,
        "Telegram 通话断了。20 秒内点下面的按钮回到通话，不然会自动挂断",
      );
  }

  /** What the call service tells whoever carries the sound. */
  private tell(id: string, event: ServerEvent) {
    const { ring } = this;
    if (ring?.id !== id) return;
    if (event.type !== "call.taken" && event.type !== "call.error") return;

    this.hangUp(ring);
    if (event.type === "call.taken") return;
    const call = this.calls.get(id);
    // Otherwise the message about the call already says what happened.
    if (call.phase === "ringing")
      this.events.emit("callerFailed", call, event.message);
  }

  private hangUp(ring: Ring) {
    this.forget(ring);
    this.link?.send({ type: "hangup", id: ring.id });
  }

  private forget(ring: Ring) {
    clearTimeout(ring.timer);
    ring.rings.resolve(false);
    this.ring = null;
  }

  private recover() {
    this.ready = false;
    if (this.ring) this.finish(this.ring, "lost");
    log("caller_exit", { retryMs: this.pause });
    this.restart = setTimeout(() => this.launch(), this.pause);
    this.pause = Math.min(this.pause * 2, this.timing.maxRestartMs);
  }

  /** Once, because every restart runs into the same trouble again. */
  private complain(trouble: Trouble) {
    if (this.told.has(trouble)) return;
    this.told.add(trouble);
    log("caller_trouble", { trouble });
    this.events.emit("callerTrouble", trouble);
  }
}

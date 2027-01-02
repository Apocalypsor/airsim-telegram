import { randomInt } from "node:crypto";
import { Long, type TelegramClient, type tl } from "@mtcute/bun";
import { CallEngine, list } from "@server/caller/engine";
import type { EndReason } from "@server/caller/protocol";
import { log } from "@server/utils/log";
import type { RTCServer } from "ntgcalls";

interface CallEvents {
  /** The phone of the owner rings, and did not refuse at once. */
  ringing(): void;
  accepted(): void;
  /** Stops while the connection is interrupted. */
  audio(frame: Uint8Array): void;
  ended(reason: EndReason): void;
}

type Telegram = Pick<TelegramClient, "call" | "onRawUpdate">;

/**
 * Telegram does not tell a refusal by the owner from one by their phone, which
 * is busy with another call. Nobody declines this fast by hand.
 */
const BUSY_MS = 1_000;

/** Calls the owner from the second account. */
export class TelegramCall {
  private readonly engine: CallEngine;
  private peer: tl.RawInputPhoneCall | null = null;
  private phase: "ringing" | "accepted" | "ended" = "ringing";
  private acceptedAt = 0;
  private connected = false;
  /** A refusal before this means "busy". */
  private rang = false;
  private ringTimer?: Timer;
  /** Updates are handled strictly in order. */
  private updates: Promise<unknown>;

  constructor(
    private readonly telegram: Telegram,
    owner: tl.TypeInputUser,
    private readonly events: CallEvents,
  ) {
    this.engine = new CallEngine({
      signaling: (data) => this.sendSignal(data),
      connected: () => {
        if (!this.connected)
          log("caller_connected", { afterMs: Date.now() - this.acceptedAt });
        this.connected = true;
      },
      interrupted: () => {
        this.connected = false;
      },
      lost: () => void this.hangUp("lost"),
      audio: (frame) => {
        // The library fills an interruption with silence, which would hide it.
        if (this.connected && this.phase === "accepted") events.audio(frame);
      },
    });
    telegram.onRawUpdate.add(this.onUpdate);
    // Updates can overtake the answer to the request, so they wait for it.
    this.updates = this.request(owner).catch((error) => {
      this.finish("lost");
      throw error;
    });
  }

  /** Rejects when Telegram refuses the call. */
  get requested() {
    return this.updates;
  }

  play(frame: Uint8Array) {
    return this.phase === "accepted" ? this.engine.play(frame) : undefined;
  }

  async hangUp(reason: EndReason = "finished") {
    if (this.phase === "ended") return;
    this.finish(reason);
    await this.discard(reason);
  }

  private async discard(reason: EndReason) {
    const { peer, acceptedAt } = this;
    // Telegram is still setting it up; `request` comes back to this.
    if (!peer) return;

    await this.telegram.call({
      _: "phone.discardCall",
      peer,
      duration: acceptedAt ? Math.round((Date.now() - acceptedAt) / 1000) : 0,
      reason: {
        _:
          reason === "lost"
            ? "phoneCallDiscardReasonDisconnect"
            : acceptedAt
              ? "phoneCallDiscardReasonHangup"
              : "phoneCallDiscardReasonMissed",
      },
      connectionId: Long.ZERO,
    });
  }

  private async request(owner: tl.TypeInputUser) {
    const dh = await this.telegram.call({
      _: "messages.getDhConfig",
      version: 0,
      randomLength: 256,
    });
    if (dh._ !== "messages.dhConfig") throw new Error("no key parameters");

    const { phoneCall } = await this.telegram.call({
      _: "phone.requestCall",
      userId: owner,
      randomId: randomInt(2 ** 31),
      gAHash: await this.engine.offer(dh),
      protocol: this.protocol(),
    });
    if (!("accessHash" in phoneCall)) throw new Error("call was not created");
    this.peer = {
      _: "inputPhoneCall",
      id: phoneCall.id,
      accessHash: phoneCall.accessHash,
    };
    if (this.phase === "ended") {
      // Hung up in the meantime, possibly before there was anything to stop.
      this.engine.stop().catch(() => {});
      await this.discard("unanswered");
    }
  }

  private readonly onUpdate = ({ update }: { update: tl.TypeUpdate }) => {
    if (
      update._ !== "updatePhoneCall" &&
      update._ !== "updatePhoneCallSignalingData"
    )
      return;

    this.updates = this.updates
      .then(() => this.apply(update))
      .catch(() => this.hangUp("lost"));
  };

  private async apply(
    update: tl.RawUpdatePhoneCall | tl.RawUpdatePhoneCallSignalingData,
  ) {
    if (this.phase === "ended" || !this.peer) return;

    if (update._ === "updatePhoneCallSignalingData") {
      if (update.phoneCallId.equals(this.peer.id))
        await this.engine.signal(update.data);
      return;
    }

    const { phoneCall } = update;
    if (!phoneCall.id.equals(this.peer.id)) return;

    if (phoneCall._ === "phoneCallWaiting" && phoneCall.receiveDate)
      this.ringTimer ??= setTimeout(() => {
        this.rang = true;
        this.events.ringing();
      }, BUSY_MS);
    if (phoneCall._ === "phoneCallAccepted") await this.accept(phoneCall.gB);
    if (phoneCall._ === "phoneCallDiscarded")
      this.finish(this.reasonOf(phoneCall.reason?._));
  }

  private async accept(gB: Uint8Array) {
    if (!this.peer || this.phase !== "ringing") return;
    clearTimeout(this.ringTimer);
    this.phase = "accepted";
    this.acceptedAt = Date.now();
    this.events.accepted();

    const { gAOrB, keyFingerprint } = await this.engine.exchange(gB);
    const { phoneCall } = await this.telegram.call({
      _: "phone.confirmCall",
      peer: this.peer,
      gA: gAOrB,
      keyFingerprint: Long.fromString(keyFingerprint.toString()),
      protocol: this.protocol(),
    });
    if (phoneCall._ !== "phoneCall") throw new Error("call was not confirmed");

    await this.engine.connect(
      phoneCall.connections.map(serverOf),
      phoneCall.protocol.libraryVersions,
      phoneCall.p2pAllowed === true,
      phoneCall.customParameters?.data,
    );
  }

  /**
   * Does not wait for the previous one: the caller hears nothing until about
   * ten of them have arrived, and the other side puts them in order itself.
   */
  private sendSignal(data: Uint8Array) {
    const { peer } = this;
    if (!peer) return;
    this.telegram
      .call({ _: "phone.sendSignalingData", peer, data })
      .catch(() => this.hangUp("lost"));
  }

  private finish(reason: EndReason) {
    if (this.phase === "ended") return;
    clearTimeout(this.ringTimer);
    this.phase = "ended";
    this.telegram.onRawUpdate.remove(this.onUpdate);
    // Nothing to stop when the library had not started yet.
    this.engine.stop().catch(() => {});
    this.events.ended(reason);
  }

  private reasonOf(
    reason: tl.TypePhoneCallDiscardReason["_"] | undefined,
  ): EndReason {
    if (reason === "phoneCallDiscardReasonDisconnect") return "lost";
    if (this.acceptedAt) return "finished";
    if (reason === "phoneCallDiscardReasonMissed") return "unanswered";
    return this.rang ? "declined" : "busy";
  }

  private protocol(): tl.RawPhoneCallProtocol {
    return { _: "phoneCallProtocol", ...this.engine.protocol };
  }
}

const serverOf = (connection: tl.TypePhoneConnection): RTCServer => {
  const { ip: ipv4, ipv6, port } = connection;
  const common = { id: BigInt(connection.id.toString()), ipv4, ipv6, port };
  return connection._ === "phoneConnectionWebrtc"
    ? {
        ...common,
        username: connection.username,
        password: connection.password,
        turn: connection.turn === true,
        stun: connection.stun === true,
        tcp: false,
      }
    : {
        ...common,
        turn: true,
        stun: false,
        tcp: connection.tcp === true,
        peerTag: list(connection.peerTag),
      };
};

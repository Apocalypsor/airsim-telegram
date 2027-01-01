import { log, tag } from "@server/utils/log";

export interface CallIdentity {
  call_id: string;
  call_uuid: string;
  generation: number;
}

/** What the Android agent executes. Field names are its wire format. */
export type AgentCommand =
  | {
      type: "dial";
      number: string;
      sim_account?: string;
      call: CallIdentity & {
        call_secret: string;
        relay_url: string;
        direction: "outgoing";
        media_transport: "legacy_pcm";
      };
    }
  | { type: "send_sms"; number: string; message: string; sim_account?: string }
  | { type: "dtmf"; number: string; call: CallIdentity }
  | { type: "call_control"; action: "reject" | "end"; call: CallIdentity };

export interface CommandResult {
  /**
   * `expired` leaves open whether the phone acted on the command; with
   * `undelivered` it is certain that the phone never saw it.
   */
  status: "completed" | "failed" | "expired" | "undelivered";
  error: string;
}

/** What the phone answers when it cannot give a plain result. */
export const PhoneError = {
  /** The call to act on is known to be over. */
  callEnded: "call_ended",
  /** The phone cannot tell which call is meant. */
  noSuchCall: "call_mismatch",
  /** The command may have been carried out before the app was restarted. */
  resultUnknown: "result_unknown",
  /** Somebody picked up on the phone itself. */
  answeredOnPhone: "answered_on_phone",
} as const;

export interface CommandSocket {
  send(text: string): void;
  close(code: number, reason: string): void;
}

interface Pending {
  payload: string;
  /** Handed to the phone at least once, whether or not it arrived. */
  delivered: boolean;
  resolve: (result: CommandResult) => void;
  result: Promise<CommandResult>;
  timer: Timer;
}

interface Channel {
  agentId: string;
  socket: CommandSocket | null;
  pending: Map<string, Pending>;
}

const MAX_PULL = 16;

/**
 * Delivers commands over the phone's socket and waits for the outcome.
 *
 * A command is sent again whenever the phone reconnects until it reports a
 * result or the command expires. That is safe because the phone answers a
 * repeated command ID from its cache instead of executing it twice.
 */
export class CommandQueue {
  private readonly channels = new Map<string, Channel>();

  /** `delivered` says that the phone may know the command from before. */
  run(
    phone: { id: string; agentId: string },
    id: string,
    command: AgentCommand,
    lifetimeMs: number,
    delivered = false,
  ): Promise<CommandResult> {
    const channel = this.channel(phone);
    const existing = channel.pending.get(id);
    if (existing) return existing.result;

    const { promise, resolve } = Promise.withResolvers<CommandResult>();
    const payload = JSON.stringify({
      ...command,
      command_id: id,
      target_agent_id: phone.agentId,
      expires_at: new Date(Date.now() + lifetimeMs).toISOString(),
    });

    channel.pending.set(id, {
      payload,
      delivered: delivered || channel.socket !== null,
      result: promise,
      resolve,
      timer: setTimeout(() => this.expire(channel, id), lifetimeMs),
    });
    channel.socket?.send(payload);

    return promise;
  }

  /** Takes a command back. True when the phone has certainly not seen it. */
  withdraw(phoneId: string, id: string): boolean {
    const channel = this.channels.get(phoneId);
    const pending = channel?.pending.get(id);
    if (!channel || !pending) return false;

    this.expire(channel, id);
    return !pending.delivered;
  }

  connect(phone: { id: string; agentId: string }, socket: CommandSocket) {
    const channel = this.channel(phone);
    channel.socket?.close(4001, "replaced by a newer connection");
    channel.socket = socket;
    for (const pending of channel.pending.values()) {
      pending.delivered = true;
      socket.send(pending.payload);
    }
    log("phone_connected", { phone: tag(phone.id) });
  }

  disconnect(phoneId: string, socket: CommandSocket) {
    const channel = this.channels.get(phoneId);
    if (channel?.socket !== socket) return;
    channel.socket = null;
    log("phone_disconnected", { phone: tag(phoneId) });
  }

  isConnected(phoneId: string) {
    return Boolean(this.channels.get(phoneId)?.socket);
  }

  /** HTTP fallback while the phone cannot hold a socket. */
  pull(phoneId: string): unknown[] {
    return [...(this.channels.get(phoneId)?.pending.values() ?? [])]
      .slice(0, MAX_PULL)
      .map((pending) => {
        pending.delivered = true;
        return JSON.parse(pending.payload);
      });
  }

  complete(phoneId: string, value: unknown) {
    const channel = this.channels.get(phoneId);
    if (!channel || typeof value !== "object" || value === null) return;

    const { command_id, status, error } = value as Record<string, unknown>;
    if (typeof command_id !== "string") return;
    if (status !== "completed" && status !== "failed") return;

    this.settle(channel, command_id.toLowerCase(), {
      status,
      error: typeof error === "string" ? error.slice(0, 500) : "",
    });
  }

  /** Drops everything for an unbound phone. */
  forget(phoneId: string) {
    const channel = this.channels.get(phoneId);
    if (!channel) return;
    channel.socket?.close(4003, "unbound");
    for (const id of [...channel.pending.keys()]) this.expire(channel, id);
    this.channels.delete(phoneId);
  }

  stop() {
    for (const { pending } of this.channels.values())
      for (const { timer } of pending.values()) clearTimeout(timer);
    this.channels.clear();
  }

  private channel(phone: { id: string; agentId: string }) {
    let channel = this.channels.get(phone.id);

    if (!channel) {
      channel = { agentId: phone.agentId, socket: null, pending: new Map() };
      this.channels.set(phone.id, channel);
    }

    return channel;
  }

  private expire(channel: Channel, id: string) {
    const delivered = channel.pending.get(id)?.delivered;
    this.settle(channel, id, {
      status: delivered ? "expired" : "undelivered",
      error: "",
    });
  }

  private settle(channel: Channel, id: string, result: CommandResult) {
    const pending = channel.pending.get(id);
    if (!pending) return;
    channel.pending.delete(id);
    clearTimeout(pending.timer);
    pending.resolve(result);
  }
}

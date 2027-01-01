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
  status: "completed" | "failed" | "expired";
  error: string;
}

export interface CommandSocket {
  send(text: string): void;
  close(code: number, reason: string): void;
}

interface Pending {
  payload: string;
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

  run(
    phone: { id: string; agentId: string },
    id: string,
    command: AgentCommand,
    lifetimeMs: number,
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
      result: promise,
      resolve,
      timer: setTimeout(
        () => this.settle(channel, id, { status: "expired", error: "" }),
        lifetimeMs,
      ),
    });
    channel.socket?.send(payload);

    return promise;
  }

  /** Withdraws a command the phone has not confirmed. */
  cancel(phoneId: string, id: string) {
    const channel = this.channels.get(phoneId);
    if (channel) this.settle(channel, id, { status: "expired", error: "" });
  }

  connect(phone: { id: string; agentId: string }, socket: CommandSocket) {
    const channel = this.channel(phone);
    channel.socket?.close(4001, "replaced by a newer connection");
    channel.socket = socket;
    for (const { payload } of channel.pending.values()) socket.send(payload);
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
      .map(({ payload }) => JSON.parse(payload));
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
    for (const id of [...channel.pending.keys()])
      this.settle(channel, id, { status: "expired", error: "" });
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

  private settle(channel: Channel, id: string, result: CommandResult) {
    const pending = channel.pending.get(id);
    if (!pending) return;
    channel.pending.delete(id);
    clearTimeout(pending.timer);
    pending.resolve(result);
  }
}

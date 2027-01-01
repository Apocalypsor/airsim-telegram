import { randomUUID } from "node:crypto";

interface Command {
  command_id: string;
  type: string;
  number?: string;
  message?: string;
  sim_account?: string;
  action?: string;
  expires_at: string;
  call?: CallDescriptor;
}

interface CallDescriptor {
  call_id: string;
  call_uuid: string;
  generation: number;
  call_secret?: string;
}

type Reply = { status: "completed" | "failed"; error?: string } | null;

/**
 * Speaks the phone's side of docs/protocol.md the way the Android agent does,
 * including answering a repeated command from memory.
 */
export class FakePhone {
  id = "";
  secret = "";
  readonly agentId = randomUUID();
  /** Every command that was executed, in order. */
  readonly executed: Command[] = [];
  /** Decides the result of a command; null means the phone stays silent. */
  handle: (command: Command) => Reply = () => ({ status: "completed" });
  private readonly results = new Map<string, Reply>();
  private socket?: WebSocket;

  constructor(public origin: string) {}

  post(path: string, body: object) {
    return fetch(this.origin + path, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        device_id: this.id,
        device_secret: this.secret,
        agent_id: this.agentId,
        ...body,
      }),
    });
  }

  async pair(code: string) {
    const response = await this.post("/v1/pair", {
      code,
      device_name: "测试手机",
      manufacturer: "motorola",
      model: "moto g",
    });
    if (response.ok) {
      const body = (await response.json()) as {
        device_id: string;
        device_secret: string;
      };
      this.id = body.device_id;
      this.secret = body.device_secret;
    }
    return response;
  }

  heartbeat() {
    return this.post("/v1/events/heartbeat", {
      event: "agent_heartbeat",
      device_name: "测试手机",
      battery: { percent: 81, charging: true, observed_at_ms: Date.now() },
      sim_slots: [
        {
          id: "sim-a",
          slot_index: 0,
          label: "卡一",
          number: "+12125550100",
          carrier_name: "T-Mobile",
          signal: { level: 3, observed_at_ms: Date.now() },
          is_default_voice: true,
        },
        { id: "sim-b", slot_index: 1, label: "卡二", is_default_sms: true },
      ],
    });
  }

  async connect() {
    const socket = new WebSocket(
      `${this.origin.replace(/^http/, "ws")}/v2/devices/${this.id}/commands/connect?agent_id=${this.agentId}`,
      { headers: { authorization: `Bearer ${this.secret}` } },
    );
    this.socket = socket;
    socket.onmessage = ({ data }) => {
      const command: Command = JSON.parse(String(data));
      const reply = this.execute(command);
      if (reply)
        socket.send(
          JSON.stringify({ command_id: command.command_id, ...reply }),
        );
    };
    await opened(socket);
  }

  disconnect() {
    this.socket?.close();
  }

  execute(command: Command): Reply {
    const known = this.results.get(command.command_id);
    if (known) return known;
    this.executed.push(command);
    const reply = this.handle(command);
    this.results.set(command.command_id, reply);
    return reply;
  }

  /** Sets the remembered result of a command that is already executed. */
  remember(commandId: string, reply: Reply) {
    this.results.set(commandId, reply);
  }

  receiveSms(fields: object = {}) {
    return this.post("/v1/events/sms", {
      event: "incoming_sms",
      delivery_id: randomUUID(),
      sender: "+12125550199",
      content: "你好",
      sim_slot: "SIM 1",
      timestamp: new Date().toISOString(),
      received_at_ms: Date.now(),
      ...fields,
    });
  }

  async ring(number = "+12125550199"): Promise<Required<CallDescriptor>> {
    const call = {
      call_id: randomUUID(),
      call_uuid: randomUUID(),
      generation: 1,
      call_secret: randomUUID(),
    };
    const response = await this.post("/v2/events/call", {
      event: "incoming_call",
      ...call,
      number,
      caller_name: "",
      slot_index: 0,
      issued_at: new Date().toISOString(),
      expires_at: new Date(Date.now() + 90_000).toISOString(),
    });
    if (response.status !== 202) throw new Error(`ring ${response.status}`);
    return call;
  }

  report(call: CallDescriptor, phase: string) {
    return this.post("/v2/events/call-state", {
      event: "call_state",
      call_id: call.call_id,
      call_uuid: call.call_uuid,
      generation: call.generation,
      phase,
    });
  }

  /** Opens the audio connection of a call, like CloudSession does. */
  async openMedia(call: CallDescriptor) {
    const media = new FakeMedia(
      `${this.origin.replace(/^http/, "ws")}/v1/calls/${call.call_uuid}/connect?role=agent&token=${call.call_secret}`,
    );
    await media.ready;
    media.status("agent_ready");
    return media;
  }
}

export class FakeMedia {
  readonly controls: { action: string; command_id: string }[] = [];
  /** Without the silence an open microphone sends all the time. */
  readonly frames: Uint8Array[] = [];
  closeCode = 0;
  readonly ready: Promise<void>;
  private readonly socket: WebSocket;

  constructor(url: string) {
    this.socket = new WebSocket(url);
    this.socket.binaryType = "arraybuffer";
    this.socket.onmessage = ({ data }) => {
      if (typeof data === "string") this.controls.push(JSON.parse(data));
      else {
        const frame = new Uint8Array(data as ArrayBuffer);
        if (frame.some((byte) => byte !== 0)) this.frames.push(frame);
      }
    };
    this.socket.onclose = ({ code }) => {
      this.closeCode = code;
    };
    this.ready = opened(this.socket);
  }

  status(status: string, message = "") {
    this.socket.send(JSON.stringify({ status, message }));
  }

  play(frame: Uint8Array<ArrayBuffer>) {
    this.socket.send(frame);
  }

  close() {
    this.socket.close();
  }
}

export const opened = (socket: WebSocket) =>
  new Promise<void>((resolve, reject) => {
    socket.addEventListener("open", () => resolve());
    socket.addEventListener("close", ({ code }) =>
      reject(new Error(`closed ${code}`)),
    );
    socket.addEventListener("error", () => reject(new Error("refused")));
  });

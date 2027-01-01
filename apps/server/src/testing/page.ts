import { opened } from "@server/testing/phone";
import type { ClientCommand, ServerEvent } from "@server/types";

/** One open Mini App page, without the user interface. */
export class FakePage {
  readonly events: ServerEvent[] = [];
  readonly frames: Uint8Array[] = [];
  closeCode = 0;
  private socket?: WebSocket;

  constructor(
    private readonly origin: string,
    private readonly initData: string,
  ) {}

  async request<T = Record<string, unknown>>(
    method: string,
    path: string,
    body?: object,
  ) {
    const response = await fetch(`${this.origin}/api${path}`, {
      method,
      headers: {
        authorization: `tma ${this.initData}`,
        ...(body ? { "content-type": "application/json" } : {}),
      },
      ...(body ? { body: JSON.stringify(body) } : {}),
    });
    return { status: response.status, body: (await response.json()) as T };
  }

  async connect() {
    const socket = new WebSocket(
      `${this.origin.replace(/^http/, "ws")}/api/ws`,
    );
    socket.binaryType = "arraybuffer";
    this.socket = socket;
    socket.onmessage = ({ data }) => {
      if (typeof data === "string") this.events.push(JSON.parse(data));
      else this.frames.push(new Uint8Array(data as ArrayBuffer));
    };
    socket.onclose = ({ code }) => {
      this.closeCode = code;
    };
    await opened(socket);
    this.send({ type: "auth", initData: this.initData });
  }

  send(command: ClientCommand) {
    this.socket?.send(JSON.stringify(command));
  }

  speak(frame: Uint8Array<ArrayBuffer>) {
    this.socket?.send(frame);
  }

  close() {
    this.socket?.close();
  }

  of<T extends ServerEvent["type"]>(type: T) {
    return this.events.filter(
      (event): event is Extract<ServerEvent, { type: T }> =>
        event.type === type,
    );
  }

  /** The last state of a call this page was told about. */
  call(id: string) {
    return this.of("call")
      .map(({ call }) => call)
      .findLast((call) => call.id === id);
  }
}

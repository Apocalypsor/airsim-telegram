import { backoff } from "@page/lib/backoff";
import type { ClientCommand, ServerEvent } from "@server/types";

export type LiveStatus = "connecting" | "open" | "waiting" | "unauthorized";

interface Options {
  url: string;
  initData: string;
  createSocket?: (url: string) => WebSocket;
  random?: () => number;
}

type Command = Exclude<ClientCommand, { type: "auth" }>;

const UNAUTHORIZED = 4401;
/** Queued sound beyond half a second would only arrive too late. */
const MAX_QUEUED_BYTES = 8000;
/** A connection that was heard from this recently is not worth replacing. */
const FRESH_MS = 2000;

/** The single connection for events, commands and the sound of a call. */
export class LiveSocket {
  status: LiveStatus = "connecting";
  onEvent: (event: ServerEvent) => void = () => {};
  onAudio: (frames: ArrayBuffer) => void = () => {};

  private socket: WebSocket | null = null;
  private attempt = 0;
  private retry: ReturnType<typeof setTimeout> | undefined;
  private heardAt = 0;
  private readonly listeners = new Set<() => void>();

  constructor(private readonly options: Options) {}

  /** For `useSyncExternalStore`. */
  readonly subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  connect() {
    if (this.status === "unauthorized") return;
    clearTimeout(this.retry);
    this.drop();
    this.setStatus("connecting");

    const {
      url,
      initData,
      createSocket = (url) => new WebSocket(url),
    } = this.options;
    const socket = createSocket(url);
    socket.binaryType = "arraybuffer";
    this.socket = socket;

    socket.onopen = () =>
      socket.send(JSON.stringify({ type: "auth", initData }));
    socket.onmessage = ({ data }: MessageEvent<string | ArrayBuffer>) => {
      this.heardAt = Date.now();
      if (typeof data !== "string") return this.onAudio(data);

      const event = JSON.parse(data) as ServerEvent;
      if (event.type === "ready") {
        this.attempt = 0;
        this.setStatus("open");
      }
      this.onEvent(event);
    };
    socket.onclose = ({ code }) => {
      this.socket = null;
      if (code === UNAUTHORIZED) return this.setStatus("unauthorized");
      this.setStatus("waiting");
      this.retry = setTimeout(
        () => this.connect(),
        backoff(this.attempt++, this.options.random),
      );
    };
  }

  /**
   * Called when the page returns or the network changes. A connection that
   * looks open may have died unnoticed while the page was suspended, so unless
   * it was just heard from, a new one is the quickest way to be sure.
   */
  revive() {
    if (Date.now() - this.heardAt < FRESH_MS && this.status === "open") return;
    this.attempt = 0;
    this.connect();
  }

  /** Returns false when there is no usable connection. */
  send(command: Command): boolean {
    if (this.status !== "open") return false;
    this.socket?.send(JSON.stringify(command));
    return true;
  }

  sendAudio(frame: Int16Array<ArrayBuffer>) {
    if (this.status !== "open" || !this.socket) return;
    if (this.socket.bufferedAmount < MAX_QUEUED_BYTES) this.socket.send(frame);
  }

  private drop() {
    if (!this.socket) return;
    this.socket.onopen = null;
    this.socket.onmessage = null;
    this.socket.onclose = null;
    this.socket.close();
    this.socket = null;
  }

  private setStatus(status: LiveStatus) {
    if (this.status === status) return;
    this.status = status;
    for (const listener of this.listeners) listener();
  }
}

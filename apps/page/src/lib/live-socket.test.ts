import {
  afterEach,
  beforeEach,
  describe,
  expect,
  jest,
  setSystemTime,
  test,
} from "bun:test";
import { backoff } from "@page/lib/backoff";
import { LiveSocket } from "@page/lib/live-socket";
import type { ServerEvent } from "@server/types";

test("waits longer each time, up to 15 seconds", () => {
  const longest = [0, 1, 2, 3, 4, 5, 6, 20].map((n) => backoff(n, () => 1));
  expect(longest).toEqual([
    500, 1000, 2000, 4000, 8000, 15_000, 15_000, 15_000,
  ]);
});

test("spreads the waiting time, but never returns at once", () => {
  expect(backoff(3, () => 0)).toBe(2000);
  expect(backoff(3, () => 0.5)).toBe(3000);
});

class FakeSocket {
  static opened: FakeSocket[] = [];
  onopen: (() => void) | null = null;
  onmessage: ((event: { data: string | ArrayBuffer }) => void) | null = null;
  onclose: ((event: { code: number }) => void) | null = null;
  bufferedAmount = 0;
  closed = false;
  sent: unknown[] = [];

  constructor() {
    FakeSocket.opened.push(this);
  }
  send(data: unknown) {
    this.sent.push(data);
  }
  close() {
    this.closed = true;
  }

  accept() {
    this.onopen?.();
    this.onmessage?.({ data: JSON.stringify({ type: "ready" }) });
  }
  lose(code = 1006) {
    this.onclose?.({ code });
  }
}

const latest = () => FakeSocket.opened.at(-1) as FakeSocket;
const count = () => FakeSocket.opened.length;

describe("live socket", () => {
  let events: ServerEvent[];
  let socket: LiveSocket;

  beforeEach(() => {
    jest.useFakeTimers();
    FakeSocket.opened = [];
    events = [];
    socket = new LiveSocket({
      url: "wss://example.test/api/ws",
      initData: "signed",
      page: "page-1",
      createSocket: () => new FakeSocket() as unknown as WebSocket,
      random: () => 1,
    });
    socket.onEvent = (event) => events.push(event);
    socket.connect();
  });
  afterEach(() => {
    jest.useRealTimers();
    setSystemTime();
  });

  test("identifies itself first and holds commands back until accepted", () => {
    expect(socket.send({ type: "call.join", id: "c1" })).toBe(false);
    latest().accept();
    expect(socket.send({ type: "call.join", id: "c1" })).toBe(true);

    expect(latest().sent.map((text) => JSON.parse(text as string))).toEqual([
      { type: "auth", initData: "signed", page: "page-1" },
      { type: "call.join", id: "c1" },
    ]);
    expect(events).toEqual([{ type: "ready" }]);
  });

  test("backs off while the server is away and starts over once it is back", () => {
    latest().lose();
    expect(socket.status).toBe("waiting");
    jest.advanceTimersByTime(499);
    expect(count()).toBe(1);
    jest.advanceTimersByTime(1);
    expect(count()).toBe(2);

    latest().lose();
    jest.advanceTimersByTime(999);
    expect(count()).toBe(2);
    jest.advanceTimersByTime(1);
    expect(count()).toBe(3);

    latest().accept();
    latest().lose();
    jest.advanceTimersByTime(500);
    expect(count()).toBe(4);
  });

  test("does not retry with an identity the server refused", () => {
    latest().lose(4401);
    jest.advanceTimersByTime(60_000);
    socket.revive();

    expect(socket.status).toBe("unauthorized");
    expect(count()).toBe(1);
  });

  test("keeps trying when the server found the login too slow", () => {
    latest().lose(4408);
    expect(socket.status).toBe("waiting");
    jest.advanceTimersByTime(500);
    expect(count()).toBe(2);
  });

  test("gives up on an attempt that stays unanswered", () => {
    const stuck = latest();
    jest.advanceTimersByTime(7999);
    expect(count()).toBe(1);
    jest.advanceTimersByTime(1);
    expect(stuck.closed).toBe(true);
    expect(count()).toBe(2);

    // Connected, but the login is never answered.
    latest().onopen?.();
    jest.advanceTimersByTime(8000);
    expect(count()).toBe(3);

    latest().accept();
    jest.advanceTimersByTime(60_000);
    expect(count()).toBe(3);
  });

  test("connects at once when the page returns, without waiting", () => {
    latest().lose();
    socket.revive();
    latest().accept();
    expect(count()).toBe(2);
    // The planned attempt is off.
    jest.advanceTimersByTime(60_000);
    expect(count()).toBe(2);
  });

  test("replaces a connection that went quiet, but not a lively one", () => {
    const first = latest();
    first.accept();
    socket.revive();
    expect(count()).toBe(1);

    setSystemTime(Date.now() + 30_000);
    socket.revive();
    expect(count()).toBe(2);
    expect(first.closed).toBe(true);
  });

  test("drops sound that could only arrive late", () => {
    latest().accept();
    const frame = new Int16Array(160);
    socket.sendAudio(frame);
    latest().bufferedAmount = 8000;
    socket.sendAudio(frame);
    expect(latest().sent.filter((data) => data === frame)).toHaveLength(1);
  });
});

import { afterEach, beforeEach, expect, jest, test } from "bun:test";
import { keys, type Pages } from "@page/lib/cache";
import type { LiveSocket, LiveStatus } from "@page/lib/live-socket";
import { RequestError } from "@page/lib/request-error";
import type { CallAudio } from "@page/modules/calls/audio/call-audio";
import { ReloadRequired } from "@page/modules/calls/audio/microphone";
import { CallController } from "@page/modules/calls/call-controller";
import type { Call, ClientCommand } from "@server/types";
import { QueryClient } from "@tanstack/react-query";

const A = "aaaaaaaa-0000-4000-8000-000000000000";
const B = "bbbbbbbb-0000-4000-8000-000000000000";

const call = (id: string, fields: Partial<Call> = {}): Call => ({
  id,
  phoneId: "p1",
  direction: "in",
  number: "+12125550100",
  name: "",
  sim: "",
  simNumber: "",
  phase: "ringing",
  answeredOn: null,
  outcome: null,
  error: null,
  at: 1000,
  answeredAt: null,
  endedAt: null,
  ...fields,
});
const request = { phoneId: "p1", number: "10086", sim: "", simNumber: "" };
const active = (id: string, fields: Partial<Call> = {}) =>
  call(id, { phase: "active", answeredOn: "app", answeredAt: 2000, ...fields });

/** A connection that accepts everything; the test decides what comes back. */
class FakeSocket {
  status: LiveStatus = "open";
  sent: ClientCommand[] = [];
  connects = 0;
  subscribe = () => () => {};
  send(command: ClientCommand) {
    if (this.status !== "open") return false;
    this.sent.push(command);
    return true;
  }
  sendAudio() {}
  connect() {
    this.connects++;
  }
}

const unreachable = () => Promise.reject(new RequestError("x", 503, false));
const missing = () => Promise.reject(new RequestError("x", 404, true));

let socket: FakeSocket;
let client: QueryClient;
let openAudio: number;
let microphone: Promise<void>;
let reloaded: string[];
let fetchCall: (id: string) => Promise<Call>;
let placeCall: () => Promise<Call>;
let calls: CallController;

/** Lets promises settle while the clock stands still or moves. */
const pass = async (milliseconds = 0) => {
  for (let i = 0; i < 20; i++) await Promise.resolve();
  for (let left = milliseconds; left > 0; left -= 100) {
    jest.advanceTimersByTime(100);
    for (let i = 0; i < 20; i++) await Promise.resolve();
  }
};
const sent = (type: ClientCommand["type"]) =>
  socket.sent.filter((command) => command.type === type);
const show = (...list: Call[]) => {
  client.setQueryData<Pages<Call>>(keys.calls, {
    pages: [list],
    pageParams: [undefined],
  });
  for (const item of list) client.setQueryData(keys.call(item.id), item);
};
/** What the page does with a `call` event. */
const report = (next: Call) => {
  calls.handleEvent({ type: "call", call: next });
  client.setQueryData(keys.call(next.id), next);
};
const talkOn = async (id: string) => {
  show(call(id));
  calls.answer(id);
  await pass();
  calls.handleEvent({ type: "call.media", id, state: "waiting" });
  report(active(id));
};

beforeEach(() => {
  jest.useFakeTimers();
  socket = new FakeSocket();
  client = new QueryClient();
  openAudio = 0;
  microphone = Promise.resolve();
  reloaded = [];
  fetchCall = unreachable;
  placeCall = unreachable;
  calls = new CallController({
    socket: socket as unknown as LiveSocket,
    client,
    openAudio: () => {
      openAudio++;
      let open = true;
      return {
        ready: microphone,
        output: { detect: async () => false },
        play() {},
        setMuted() {},
        playKey() {},
        close() {
          if (open) openAudio--;
          open = false;
        },
      } as unknown as CallAudio;
    },
    fetchCall: (id) => fetchCall(id),
    placeCall: () => placeCall(),
    reload: ({ type }) => reloaded.push(type),
    feedback: () => {},
  });
});
afterEach(() => {
  client.clear();
  jest.useRealTimers();
});

test("rejecting a second call leaves the current one alone", async () => {
  await talkOn(A);
  calls.hangUp(B);

  expect(sent("call.hangup")).toEqual([{ type: "call.hangup", id: B }]);
  expect(openAudio).toBe(1);
  expect(calls.getState()).toMatchObject({ id: A, step: "joined" });
  expect(calls.isLive(call(B))).toBe(false);
});

test("a hang-up nobody confirms replaces the connection until it is", async () => {
  // Like a network that went away: no answer, and no error either.
  fetchCall = () => new Promise(() => {});
  await talkOn(A);
  calls.hangUp(A);
  expect(openAudio).toBe(0);
  await pass(3000);
  expect(socket.connects).toBe(1);

  // The new connection dies as quietly as the first one.
  calls.handleEvent({ type: "ready" });
  expect(sent("call.hangup")).toHaveLength(2);
  await pass(3000);
  expect(socket.connects).toBe(2);

  calls.handleEvent({ type: "ready" });
  report(active(A, { phase: "ended", outcome: "completed" }));
  await pass(20_000);
  expect(sent("call.hangup")).toHaveLength(3);
  expect(socket.connects).toBe(2);
});

test("a confirmed hang-up does not disturb the connection", async () => {
  await talkOn(A);
  calls.hangUp(A);
  report(active(A, { phase: "ended", outcome: "completed" }));
  await pass(20_000);
  expect(socket.connects).toBe(0);
});

test("a hang-up while disconnected does not wait for the next attempt", async () => {
  await talkOn(A);
  socket.status = "waiting";
  calls.hangUp(A);
  expect(socket.connects).toBe(1);

  socket.status = "open";
  calls.handleEvent({ type: "ready" });
  expect(sent("call.hangup")).toHaveLength(1);
});

test("rejecting too late, after the phone picked up, ends the repeating", async () => {
  show(call(A));
  fetchCall = async () => active(A, { answeredOn: "phone" });
  calls.hangUp(A);
  await pass(30_000);
  expect(socket.connects).toBe(0);
});

test("a failed key and a failed request do not drop the call", async () => {
  await talkOn(A);
  calls.handleEvent({ type: "call.error", id: A, message: "按键没有发送成功" });
  await pass(5000);

  expect(openAudio).toBe(1);
  expect(calls.getState()).toMatchObject({ id: A, step: "joined" });
});

test("a call that is over is let go once the server can say so", async () => {
  await talkOn(A);
  calls.handleEvent({ type: "call.error", id: A, message: "通话已结束" });
  await pass(1000);
  expect(openAudio).toBe(1);

  fetchCall = missing;
  await pass(10_000);
  expect(openAudio).toBe(0);
  expect(calls.getState().step).toBeNull();
});

test("reconnecting while dialling does not cancel the dial", async () => {
  const id = calls.dial(request) as string;
  await pass();
  calls.handleEvent({ type: "ready" });
  expect(sent("call.join")).toEqual([]);

  placeCall = async () =>
    call(id, { direction: "out", phase: "dialing", answeredOn: "app" });
  await pass(2000);
  expect(openAudio).toBe(1);
  expect(sent("call.join")).toEqual([{ type: "call.join", id }]);
});

test("only a repeated claim gives way to another page", async () => {
  await talkOn(A);
  expect(sent("call.answer")).toEqual([{ type: "call.answer", id: A }]);

  calls.handleEvent({ type: "ready" });
  expect(sent("call.answer").at(-1)).toEqual({
    type: "call.answer",
    id: A,
    resume: true,
  });

  calls.handleEvent({ type: "call.taken", id: A });
  expect(calls.getState()).toMatchObject({ id: A, step: "taken" });
  expect(openAudio).toBe(0);
  calls.handleEvent({ type: "ready" });
  expect(sent("call.answer")).toHaveLength(2);

  calls.join(A);
  await pass();
  expect(sent("call.join")).toEqual([{ type: "call.join", id: A }]);
});

test("a tap while disconnected still counts as a tap afterwards", async () => {
  show(active(A));
  socket.status = "waiting";
  calls.join(A);
  await pass();
  socket.status = "open";
  calls.handleEvent({ type: "ready" });
  expect(sent("call.join")).toEqual([{ type: "call.join", id: A }]);
});

test("a microphone that needs a reload neither answers nor dials", async () => {
  microphone = Promise.reject(new ReloadRequired());
  show(call(A));
  calls.answer(A);
  await pass();
  calls.dial(request);
  await pass();

  expect(reloaded).toEqual(["answer", "dial"]);
  expect(socket.sent).toEqual([]);
  expect(openAudio).toBe(0);
  expect(calls.getState().problem).toBeNull();
});

test("an answer that goes through after all asks for the user", async () => {
  show(call(A));
  fetchCall = async () => call(A);
  calls.answer(A);
  await pass();
  calls.handleEvent({ type: "call.error", id: A, message: "手机没有响应" });
  await pass();
  expect(calls.getState()).toMatchObject({ id: A, notice: "手机没有响应" });
  expect(calls.isWaiting(call(A))).toBe(false);

  report(active(A));
  expect(calls.isWaiting(active(A))).toBe(true);
  // Calls of other pages are none of our business.
  expect(calls.isWaiting(active(B))).toBe(false);

  calls.join(A);
  expect(calls.isWaiting(active(A))).toBe(false);
});

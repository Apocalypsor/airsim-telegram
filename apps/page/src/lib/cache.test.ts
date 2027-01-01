import { beforeEach, describe, expect, test } from "bun:test";
import {
  applyEvent,
  clearUnread,
  keys,
  type Pages,
  putCall,
  putMessage,
  type Session,
} from "@page/lib/cache";
import type { Call, Message, Phone, Thread } from "@server/types";
import { InfiniteQueryObserver, QueryClient } from "@tanstack/react-query";

let client: QueryClient;
beforeEach(() => {
  client = new QueryClient();
});

const message = (fields: Partial<Message> = {}): Message => ({
  id: "m1",
  phoneId: "p1",
  peer: "+12125550100",
  name: "",
  direction: "in",
  body: "你好",
  sim: "SIM 1",
  simNumber: "",
  status: "received",
  error: null,
  at: 1000,
  ...fields,
});

const call = (fields: Partial<Call> = {}): Call => ({
  id: "c1",
  phoneId: "p1",
  direction: "in",
  number: "+12125550100",
  name: "",
  sim: "SIM 1",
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

const phone = (fields: Partial<Phone> = {}): Phone => ({
  id: "p1",
  name: "Moto",
  model: "moto g",
  online: true,
  lastSeenAt: 1,
  pairedAt: 1,
  battery: null,
  sims: [],
  ...fields,
});

const pages = <T>(...pages: T[][]): Pages<T> => ({
  pages,
  pageParams: pages.map(() => undefined),
});

const messagesKey = keys.messages("p1", "+12125550100");
const shownMessages = () =>
  client
    .getQueryData<Pages<Message>>(messagesKey)
    ?.pages.map((page) => page.map(({ id }) => id));
const shownThreads = () => client.getQueryData<Thread[]>(keys.threads);

describe("messages", () => {
  test("a new SMS appears in the conversation and moves its thread up", () => {
    const other = message({ id: "m0", peer: "10086", at: 900 });
    const old = message({ at: 800 });
    client.setQueryData(messagesKey, pages([old], []));
    client.setQueryData(keys.threads, [
      { phoneId: "p1", peer: "10086", name: "", unread: 0, lastMessage: other },
      { phoneId: "p1", peer: old.peer, name: "", unread: 1, lastMessage: old },
    ]);

    const next = message({ id: "m2", body: "新的", at: 1000 });
    applyEvent(client, { type: "message", message: next });

    expect(shownMessages()).toEqual([["m2", "m1"], []]);
    expect(shownThreads()?.[0]).toMatchObject({
      peer: old.peer,
      unread: 2,
      lastMessage: { body: "新的" },
    });
    expect(shownThreads()).toHaveLength(2);
  });

  test("the first SMS of a sender creates a thread", () => {
    client.setQueryData(keys.threads, []);
    applyEvent(client, { type: "message", message: message() });
    expect(shownThreads()).toMatchObject([{ unread: 1, peer: "+12125550100" }]);
  });

  test("a status change replaces the message and is not news", () => {
    const sending = message({ direction: "out", status: "sending" });
    client.setQueryData(messagesKey, pages([sending], []));
    client.setQueryData(keys.threads, []);
    applyEvent(client, { type: "message", message: sending });
    const failed = message({
      direction: "out",
      status: "failed",
      error: "没有信号",
    });
    applyEvent(client, { type: "message", message: failed });

    expect(client.getQueryData<Pages<Message>>(messagesKey)?.pages[0]).toEqual([
      failed,
    ]);
    expect(shownThreads()).toMatchObject([
      { unread: 0, lastMessage: { status: "failed" } },
    ]);
  });

  test("a late SMS is put where it belongs", () => {
    client.setQueryData(
      messagesKey,
      pages(
        [message({ id: "m9", at: 900 }), message({ id: "m7", at: 700 })],
        [message({ id: "m5", at: 500 }), message({ id: "m3", at: 300 })],
      ),
    );
    const add = (id: string, at: number) =>
      applyEvent(client, { type: "message", message: message({ id, at }) });

    add("m8", 800);
    add("m4", 400);
    // Older than what was loaded: scrolling further will find it.
    add("m1", 100);

    expect(shownMessages()).toEqual([
      ["m9", "m8", "m7"],
      ["m5", "m4", "m3"],
    ]);
  });

  test("a late SMS counts as unread but does not become the preview", () => {
    client.setQueryData(keys.threads, []);
    applyEvent(client, { type: "message", message: message({ at: 900 }) });
    applyEvent(client, {
      type: "message",
      message: message({ id: "m0", at: 100, body: "旧的" }),
    });
    expect(shownThreads()).toMatchObject([
      { unread: 2, lastMessage: { id: "m1" } },
    ]);
  });

  test("reading clears only that thread", () => {
    client.setQueryData(keys.threads, []);
    applyEvent(client, { type: "message", message: message() });
    applyEvent(client, {
      type: "message",
      message: message({ id: "m2", peer: "10086" }),
    });
    clearUnread(client, "p1", "10086");

    expect(
      shownThreads()?.map(({ peer, unread }) => [peer, unread]),
    ).toContainEqual(["10086", 0]);
    expect(
      shownThreads()?.map(({ peer, unread }) => [peer, unread]),
    ).toContainEqual(["+12125550100", 1]);
  });

  test("nothing is invented for lists that were never loaded", () => {
    applyEvent(client, { type: "message", message: message() });
    expect(shownMessages()).toBeUndefined();
    expect(shownThreads()).toBeUndefined();
  });
});

test("an answer that arrives after its events changes nothing", () => {
  const sending = message({ direction: "out", status: "sending" });
  client.setQueryData(messagesKey, pages<Message>([]));
  client.setQueryData(keys.threads, []);
  client.setQueryData(keys.calls, pages<Call>([]));
  applyEvent(client, {
    type: "message",
    message: { ...sending, status: "sent" },
  });
  applyEvent(client, { type: "call", call: call({ phase: "active" }) });

  putMessage(client, sending);
  putCall(client, call({ phase: "dialing" }));

  expect(client.getQueryData<Pages<Message>>(messagesKey)?.pages).toMatchObject(
    [[{ status: "sent" }]],
  );
  expect(shownThreads()).toMatchObject([{ lastMessage: { status: "sent" } }]);
  expect(client.getQueryData<Pages<Call>>(keys.calls)?.pages).toMatchObject([
    [{ phase: "active" }],
  ]);
  expect(client.getQueryData<Call>(keys.call("c1"))?.phase).toBe("active");
});

test("a call is added once and then updated in place", () => {
  client.setQueryData(keys.calls, pages<Call>([]));
  applyEvent(client, { type: "call", call: call() });
  const ended = call({ phase: "ended", outcome: "missed" });
  applyEvent(client, { type: "call", call: ended });

  expect(client.getQueryData<Pages<Call>>(keys.calls)?.pages).toEqual([
    [ended],
  ]);
  expect(client.getQueryData<Call>(keys.call("c1"))).toEqual(ended);
});

describe("phones", () => {
  test("are added and updated in the order of the server", () => {
    client.setQueryData<Session>(keys.session, {
      botUsername: "bot",
      phones: [phone()],
    });
    applyEvent(client, {
      type: "phone",
      phone: phone({ id: "p2", name: "A52" }),
    });
    applyEvent(client, { type: "phone", phone: phone({ online: false }) });

    expect(client.getQueryData<Session>(keys.session)?.phones).toMatchObject([
      { id: "p2" },
      { id: "p1", online: false },
    ]);
  });

  test("take their messages and calls along when removed", () => {
    client.setQueryData<Session>(keys.session, {
      botUsername: "bot",
      phones: [phone(), phone({ id: "p2" })],
    });
    client.setQueryData(keys.threads, []);
    applyEvent(client, { type: "message", message: message() });
    client.setQueryData(
      keys.calls,
      pages([call(), call({ id: "c2", phoneId: "p2" })]),
    );
    client.setQueryData(messagesKey, pages([message()]));

    applyEvent(client, { type: "phone.removed", id: "p1" });

    expect(client.getQueryData<Session>(keys.session)?.phones).toMatchObject([
      { id: "p2" },
    ]);
    expect(shownThreads()).toEqual([]);
    expect(client.getQueryData<Pages<Call>>(keys.calls)?.pages).toMatchObject([
      [{ id: "c2" }],
    ]);
    expect(shownMessages()).toBeUndefined();
  });
});

test.each([
  ["refresh", pages<Call>([])],
  ["first load", undefined],
])("an event that overtakes a running %s is not lost", async (_, loaded) => {
  const answers = [[], [call()]];
  const replies: (() => void)[] = [];

  if (loaded) client.setQueryData(keys.calls, loaded);
  const observer = new InfiniteQueryObserver(client, {
    queryKey: keys.calls,
    queryFn: () =>
      new Promise<Call[]>((resolve) => {
        const answer = answers.shift() ?? [];
        replies.push(() => resolve(answer));
      }),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: () => undefined,
  });
  const stop = observer.subscribe(() => {});
  await Bun.sleep(0);

  // The server read its list, then the call came in.
  applyEvent(client, { type: "call", call: call() });
  await Bun.sleep(0);
  for (const reply of replies) reply();
  await Bun.sleep(0);
  stop();

  expect(client.getQueryData<Pages<Call>>(keys.calls)?.pages).toEqual([
    [call()],
  ]);
});

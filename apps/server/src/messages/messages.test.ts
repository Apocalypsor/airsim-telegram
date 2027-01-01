import { afterEach, beforeEach, describe, expect, test } from "bun:test";
import { randomUUID } from "node:crypto";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { eventually, startHarness } from "@server/testing/harness";
import type { FakePage } from "@server/testing/page";
import type { FakePhone } from "@server/testing/phone";
import type { Message, Thread } from "@server/types";

let app: Awaited<ReturnType<typeof startHarness>>;
let phone: FakePhone;
let page: FakePage;

beforeEach(async () => {
  app = await startHarness();
  phone = await app.phone();
  page = app.page();
  await page.connect();
  await eventually(() => page.of("ready").length);
});

afterEach(() => app.stop());

const notices = () =>
  app.telegram.messages.filter(({ text }) => text.startsWith("💬"));
const sent = () => phone.executed.filter(({ type }) => type === "send_sms");
const threads = async () =>
  (await page.request<Thread[]>("GET", "/threads")).body;
const write = (fields: object = {}) =>
  page.request<Message>("POST", "/messages", {
    id: randomUUID(),
    phoneId: phone.id,
    to: "+12125550199",
    body: "收到",
    ...fields,
  });
const lastState = (id: string) =>
  page
    .of("message")
    .map(({ message }) => message)
    .findLast((message) => message.id === id);

describe("receiving", () => {
  test("reaches the chat, the page and the thread list once", async () => {
    const delivery = {
      delivery_id: "d1",
      content: "验证码 482913，请勿泄露",
      sender_name: "银行",
    };
    expect((await phone.receiveSms(delivery)).status).toBe(202);
    expect((await phone.receiveSms(delivery)).status).toBe(202);

    const notice = await eventually(() => notices()[0]);
    expect(notice.text).toBe(
      "💬 银行（+12125550199） · SIM 1\n\n验证码 482913，请勿泄露",
    );
    const [copy, open] = notice.reply_markup?.inline_keyboard[0] ?? [];
    expect(copy).toEqual({
      text: "复制 482913",
      copy_text: { text: "482913" },
    });
    expect(open?.web_app?.url).toBe(
      `https://sim.example.com/?phone=${phone.id}&peer=%2B12125550199`,
    );
    expect(notice.disable_notification).toBe(false);

    await Bun.sleep(30);
    expect(notices()).toHaveLength(1);
    expect(page.of("message")).toHaveLength(1);
    expect(await threads()).toMatchObject([
      { peer: "+12125550199", name: "银行", unread: 1 },
    ]);
  });

  test("an old SMS arrives silently", async () => {
    const at = Date.now() - 60 * 60_000;
    await phone.receiveSms({
      received_at_ms: at,
      timestamp: new Date(at).toISOString(),
    });
    const notice = await eventually(() => notices()[0]);
    expect(notice.disable_notification).toBe(true);
    expect((await threads())[0]?.lastMessage.at).toBe(at);
  });

  test("answers a malformed SMS with the text that makes the phone drop it", async () => {
    const response = await phone.receiveSms({ content: "" });
    expect(response.status).toBe(400);
    expect(await response.text()).toBe('{"error":"invalid incoming SMS"}');
  });

  test("a Telegram outage does not lose the SMS", async () => {
    app.telegram.broken.add("sendMessage");
    await phone.receiveSms();
    expect((await threads()).length).toBe(1);
    app.telegram.broken.clear();
    await eventually(() => notices().length, 15_000);
  }, 20_000);

  test("the same person in another number format stays one thread", async () => {
    await phone.receiveSms({ sender: "+12125550199" });
    await write({ to: "(212) 555-0199" });
    expect(await threads()).toHaveLength(1);
    await phone.receiveSms({ sender: "10086" });
    expect(await threads()).toHaveLength(2);
  });
});

describe("sending", () => {
  test("reports the phone's confirmation and replies from the same SIM", async () => {
    await phone.receiveSms({ sim_slot: "SIM 2" });
    const { body } = await write();
    expect(body).toMatchObject({ status: "sending", sim: "SIM 2" });
    await eventually(() => lastState(body.id)?.status === "sent");
    expect(sent()).toMatchObject([
      { number: "+12125550199", message: "收到", sim_account: "sim-b" },
    ]);
  });

  test("the same request never sends twice", async () => {
    const id = randomUUID();
    await Promise.all([write({ id }), write({ id }), write({ id })]);
    await eventually(() => lastState(id)?.status === "sent");
    await write({ id });
    phone.disconnect();
    await Bun.sleep(20);
    await phone.connect();
    await Bun.sleep(30);
    expect(sent()).toHaveLength(1);
  });

  test("a lost confirmation is recovered without sending again", async () => {
    // The phone sends the SMS, but its connection drops before it can say so.
    phone.handle = () => {
      phone.disconnect();
      return { status: "completed" };
    };
    const { body } = await write();
    await eventually(() => sent().length);
    await Bun.sleep(30);
    expect(lastState(body.id)?.status).toBe("sending");
    await phone.connect();
    await eventually(() => lastState(body.id)?.status === "sent");
    expect(sent()).toHaveLength(1);
  });

  test("works over the HTTP fallback", async () => {
    phone.disconnect();
    await Bun.sleep(20);
    const { body } = await write();
    const pulled = (await (
      await phone.post("/v2/commands/pull", {})
    ).json()) as { commands: Parameters<FakePhone["execute"]>[0][] };
    for (const command of pulled.commands)
      await phone.post("/v2/commands/complete", {
        command_id: command.command_id,
        ...phone.execute(command),
      });
    await eventually(() => lastState(body.id)?.status === "sent");
  });

  test("a failure reaches the page and the chat", async () => {
    phone.handle = () => ({ status: "failed", error: "没有信号" });
    const { body } = await write();
    await eventually(() => lastState(body.id)?.status === "failed");
    expect(lastState(body.id)?.error).toBe("没有信号");
    await eventually(() =>
      app.telegram.messages.find(
        ({ text }) =>
          text.includes("短信没有发出") && text.includes("没有信号"),
      ),
    );
  });

  test("refuses what cannot be sent", async () => {
    expect((await write({ to: "abc" })).body).toMatchObject({
      code: "INVALID_NUMBER",
    });
    expect((await write({ body: "  " })).body).toMatchObject({
      code: "EMPTY_MESSAGE",
    });
    expect((await write({ simId: "gone" })).body).toMatchObject({
      code: "SIM_NOT_FOUND",
    });
    expect((await write({ phoneId: randomUUID() })).status).toBe(404);
    expect(sent()).toHaveLength(0);
  });

  test("an SMS interrupted by a restart is finished, not repeated", async () => {
    const directory = mkdtempSync(join(tmpdir(), "airsim-telegram-"));
    const before = await startHarness({ dataDirectory: directory });
    const device = await before.phone();
    device.handle = () => null;
    const id = randomUUID();
    await before.page().request("POST", "/messages", {
      id,
      phoneId: device.id,
      to: "10086",
      body: "1",
    });
    await eventually(() => device.executed.length);
    await before.stop();

    const after = await startHarness({ dataDirectory: directory });
    const client = after.page();
    device.origin = after.origin;
    // The phone remembers that it has already sent this one.
    device.remember(id, { status: "completed" });
    await device.connect();
    await eventually(async () => {
      const { body } = await client.request<Thread[]>("GET", "/threads");
      return body[0]?.lastMessage.status === "sent";
    });
    expect(device.executed).toHaveLength(1);
    await after.stop();
    rmSync(directory, { recursive: true });
  });
});

describe("replying in the chat", () => {
  test("answers the SMS it replies to", async () => {
    await phone.receiveSms();
    const notice = await eventually(() => notices()[0]);
    await eventually(() => notice.message_id);
    await Bun.sleep(20);
    const reply = app.telegram.write("马上到", { replyTo: notice.message_id });
    await eventually(() => sent().length);
    expect(sent()[0]).toMatchObject({
      number: "+12125550199",
      message: "马上到",
    });
    await eventually(() => app.telegram.reactions.get(reply) === "👍");
  });

  test("never sends text that is not a reply, or from someone else", async () => {
    await phone.receiveSms();
    const notice = await eventually(() => notices()[0]);
    app.telegram.write("你好");
    await eventually(() =>
      app.telegram.messages.find(({ text }) => text.includes("请直接回复")),
    );
    app.telegram.write("hi", { from: 666, replyTo: notice.message_id });
    await Bun.sleep(50);
    expect(sent()).toHaveLength(0);
  });
});

describe("history", () => {
  test("pages backwards without gaps and marks as read", async () => {
    const start = Date.now() - 1_000;
    for (let index = 0; index < 120; index++)
      await phone.receiveSms({
        content: `第 ${index} 条`,
        // Several share one timestamp, which must not confuse paging.
        received_at_ms: start + Math.floor(index / 4),
      });

    const seen = new Set<string>();
    let before = "";
    for (;;) {
      const { body } = await page.request<Message[]>(
        "GET",
        `/messages?phoneId=${phone.id}&peer=%2B12125550199${before}`,
      );
      if (body.length === 0) break;
      for (const { id } of body) seen.add(id);
      before = `&before=${body.at(-1)?.id}`;
    }
    expect(seen.size).toBe(120);

    expect((await threads())[0]?.unread).toBe(120);
    await page.request("POST", "/threads/read", {
      phoneId: phone.id,
      peer: "+12125550199",
    });
    expect((await threads())[0]?.unread).toBe(0);
  });
});

import { afterEach, beforeEach, describe, expect, test } from "bun:test";
import { randomUUID } from "node:crypto";
import { FakeCaller } from "@server/testing/caller";
import {
  eventually,
  type Harness,
  OWNER,
  startHarness,
  withDirectory,
} from "@server/testing/harness";
import type { FakePhone } from "@server/testing/phone";
import { BOT_ID } from "@server/testing/telegram";

const BANK = "+12125550199";
const FRIEND = "+12125550177";
const STRANGER = 666;

let caller: FakeCaller;
let app: Harness;
let phone: FakePhone;

beforeEach(async () => {
  caller = new FakeCaller();
  app = await startHarness({
    startCaller: caller.start,
    callerTiming: { ringMs: 200, restartMs: 20, maxRestartMs: 40 },
  });
  phone = await app.phone();
});

afterEach(() => app.stop());

const sent = () => phone.executed.filter(({ type }) => type === "send_sms");
const privately = (at = app) =>
  at.telegram.messages.filter(({ chat_id }) => chat_id === OWNER);
const titles = () => [...app.telegram.group.topics.values()];
/** The thread of the only topic of this sender. */
const threadOf = (name: string, at = app) => {
  const found = [...at.telegram.group.topics].filter(([, title]) =>
    title.endsWith(`] ${name}`),
  );
  return found.length === 1 ? found[0]?.[0] : undefined;
};
const inTopic = (name: string, at = app) => {
  const thread = threadOf(name, at);
  return at.telegram.messages.filter(
    ({ chat_id, message_thread_id }) =>
      chat_id === at.telegram.group.id &&
      thread !== undefined &&
      message_thread_id === thread,
  );
};
const shown = (name: string, text: string, at = app) =>
  eventually(() =>
    inTopic(name, at).find((message) => message.text.includes(text)),
  );
const told = (text: string, at = app) =>
  eventually(() =>
    privately(at).find((message) => message.text.includes(text)),
  );

/** The owner adds the bot to a group that is ready for it. */
const join = async (at = app) => {
  at.telegram.enterGroup(BOT_ID);
  await told("✅ 短信和来电会发到群里", at);
};

/** Writes in the topic of this name. */
const write = (text: string, name: string, replyTo?: number) =>
  app.telegram.write(text, {
    chat: app.telegram.group.id,
    thread: threadOf(name),
    ...(replyTo ? { replyTo } : {}),
  });

/** Where a button in a group leads; the page unpacks it the same way. */
const destination = (url = "") => {
  const { origin, pathname, searchParams } = new URL(url);
  expect(origin + pathname).toBe("https://t.me/test_sim_bot");
  const word = searchParams.get("startapp") ?? "";
  // All that Telegram lets through.
  expect(word).toMatch(/^[\w-]{1,512}$/);
  return Object.fromEntries(
    new URLSearchParams(Buffer.from(word, "base64url").toString()),
  );
};

describe("a conversation", () => {
  test("keeps its SMS and calls together, apart from others", async () => {
    await join();
    await phone.receiveSms({ sender: BANK, content: "验证码 482913" });
    await phone.receiveSms({ sender: FRIEND, content: "在吗" });
    // The carrier leaves out the country.
    const call = await phone.ring("2125550199");

    const notice = await shown(BANK, "482913");
    const [copy, open] = notice.reply_markup?.inline_keyboard[0] ?? [];
    expect(copy?.copy_text?.text).toBe("482913");
    expect(destination(open?.url)).toEqual({ phone: phone.id, peer: BANK });

    const ringing = await shown(BANK, "📞 来电");
    const [answer, reject] = ringing.reply_markup?.inline_keyboard[0] ?? [];
    expect(destination(answer?.url)).toEqual({ call: call.call_uuid });
    expect(reject?.callback_data).toBe(`reject:${call.call_uuid}`);

    await phone.report(call, "ended");
    await eventually(() => ringing.text.startsWith("📵 未接来电"));
    await shown(FRIEND, "在吗");
    expect(inTopic(BANK)).toHaveLength(2);
    expect(app.telegram.group.topics.size).toBe(2);
    expect(privately().some(({ text }) => /482913|在吗|来电$/.test(text))).toBe(
      false,
    );
  });

  test("can be rejected from its topic", async () => {
    await join();
    const call = await phone.ring();
    await shown(BANK, "📞 来电");
    app.telegram.press(
      `reject:${call.call_uuid}`,
      OWNER,
      app.telegram.group.id,
    );
    await shown(BANK, "🚫 已拒接");
  });

  test("also shows what was sent and dialled in the Mini App", async () => {
    await join();
    const page = app.page();
    await page.request("POST", "/messages", {
      id: randomUUID(),
      phoneId: phone.id,
      to: BANK,
      body: "收到",
    });
    expect(
      (await shown(BANK, "📤 已发短信\n\n收到")).disable_notification,
    ).toBe(true);

    const id = randomUUID();
    await page.request("POST", "/calls", {
      id,
      phoneId: phone.id,
      number: BANK,
    });
    const { call } = await eventually(() =>
      phone.executed.find(({ type }) => type === "dial"),
    );
    if (!call) throw new Error("dial without call");
    await phone.report(call, "ended");
    const record = await shown(BANK, "📤 拨出，没有接通");
    const [again] = record.reply_markup?.inline_keyboard[0] ?? [];
    expect(destination(again?.url)).toEqual({ phone: phone.id, dial: BANK });
    expect(inTopic(BANK)).toHaveLength(2);
  });

  test("is titled with its SIM and the sender", async () => {
    await join();
    await phone.heartbeat("工作", "");
    await phone.receiveSms({ content: "一" });
    await shown(BANK, "一");
    expect(titles()).toEqual([`[工作] ${BANK}`]);

    await phone.receiveSms({ content: "二", sim_slot: "SIM 2" });
    await shown(BANK, "二");
    // That SIM has neither a name nor a number.
    expect(titles()).toEqual([`[测试手机] ${BANK}`]);
  });

  test("is retitled as soon as its SIM gets another name", async () => {
    await join();
    await phone.receiveSms({ content: "一", sender_name: "银行" });
    await shown("银行", "一");
    // What an older app sends as the carrier can be the owner's name.
    expect(titles()).toEqual(["[T-Mobile] 银行"]);

    await phone.heartbeat("工作");
    await eventually(() => titles()[0] === "[工作] 银行");
    await phone.heartbeat("");
    await eventually(() => titles()[0] === "[+12125550100] 银行");
    expect(inTopic("银行")).toHaveLength(1);
  });

  test("takes the name of the contact once it is known", async () => {
    await join();
    await phone.receiveSms({ content: "一" });
    await shown(BANK, "一");
    await phone.receiveSms({ content: "二", sender_name: "银行" });
    await shown("银行", "二");
    expect(inTopic("银行")).toHaveLength(2);
  });

  test("is opened again after its topic was deleted", async () => {
    await join();
    await phone.receiveSms({ content: "一" });
    await shown(BANK, "一");
    app.telegram.group.topics.clear();
    await phone.receiveSms({ content: "二" });
    await shown(BANK, "二");
  });

  test("goes to the private chat when its topic cannot be made", async () => {
    await join();
    app.telegram.group.can_manage_topics = false;
    await phone.receiveSms({ content: "在吗" });
    const notice = await told("在吗");
    expect(
      notice.reply_markup?.inline_keyboard[0]?.[0]?.web_app?.url,
    ).toContain("peer=");
  });
});

describe("the second account", () => {
  test("rings the iPhone while the topic keeps the record", async () => {
    await join();
    const { call_uuid: id, ...call } = await phone.ring();
    await eventually(() => caller.of("ring").length);
    caller.tell({ type: "ringing", id });
    const record = await shown(BANK, "📞 来电");
    expect(record.disable_notification).toBe(true);

    const media = await phone.openMedia({ ...call, call_uuid: id });
    caller.tell({ type: "accepted", id });
    await eventually(() => media.controls[0]?.action === "answer");
    media.status("answer_ok");
    media.status("active");
    await eventually(() => record.text.startsWith("📞 通话中"));

    caller.tell({ type: "ended", id, reason: "lost" });
    const warning = await shown(BANK, "⚠️ Telegram 通话断了");
    const [back] = warning.reply_markup?.inline_keyboard[0] ?? [];
    expect(destination(back?.url)).toEqual({ call: id });
    await eventually(() => record.text.startsWith("☎️ 通话结束 · "));
  });
});

describe("writing in a topic", () => {
  beforeEach(async () => {
    await join();
    await phone.receiveSms({ content: "一", sim_slot: "SIM 1" });
    await phone.receiveSms({ content: "二", sim_slot: "SIM 2" });
    await shown(BANK, "二");
  });

  test("sends one SMS through the SIM used last", async () => {
    const reply = write("马上到", BANK);
    await eventually(() => app.telegram.reactions.get(reply) === "👍");
    app.telegram.repeatUpdate();
    write("/start", BANK);
    await shown(BANK, "这条没有当短信发出");
    expect(sent()).toMatchObject([
      { number: BANK, message: "马上到", sim_account: "sim-b" },
    ]);
    // It is already there, in the owner's own words.
    expect(inTopic(BANK).some(({ text }) => text.includes("已发短信"))).toBe(
      false,
    );
  });

  test("answers through the SIM of the SMS it replies to", async () => {
    const first = await shown(BANK, "一");
    // The next notice proves that this one is on record.
    write("好", BANK, first.message_id);
    await eventually(() => sent().length);
    expect(sent()[0]?.sim_account).toBe("sim-a");
  });

  test("says in the topic why an SMS was not sent", async () => {
    phone.handle = () => ({ status: "failed", error: "没有信号" });
    write("马上到", BANK);
    await shown(BANK, "没有信号");

    app.telegram.send(
      { photo: [{ file_id: "1", file_unique_id: "1", width: 1, height: 1 }] },
      { chat: app.telegram.group.id, thread: threadOf(BANK) },
    );
    await shown(BANK, "短信只能发文字");

    const call = await phone.ring("");
    await shown("未知号码", "📞 来电");
    await phone.report(call, "ended");
    write("你是谁", "未知号码");
    await shown("未知号码", "⚠️ 没有发出：号码格式不对");
  });

  test("never sends what belongs to nobody or comes from a stranger", async () => {
    const { group } = app.telegram;
    const thread = threadOf(BANK);
    app.telegram.write("hi", { from: STRANGER, chat: group.id, thread });
    app.telegram.write("hi", { chat: group.id - 1, thread });
    app.telegram.write("hi", { chat: group.id });
    await eventually(() =>
      app.telegram.messages.find(({ text }) =>
        text.includes("请写在对方的话题里"),
      ),
    );
    // The same message number, but in the private chat.
    const { message_id } = await shown(BANK, "一");
    app.telegram.write("hi", { replyTo: message_id });
    await told("请直接回复");
    expect(sent()).toEqual([]);
  });
});

describe("the group", () => {
  const { stringContaining } = expect;

  /** Receives an SMS and returns the chat that shows it. */
  const chatOf = async (content: string) => {
    await phone.receiveSms({ content });
    const notice = await eventually(() =>
      app.telegram.messages.find(({ text }) => text.endsWith(content)),
    );
    return notice.chat_id;
  };

  test.each([
    ["打开“话题”", "is_forum"],
    ["“管理话题”权限", "can_manage_topics"],
    ["Main Mini App", "has_main_web_app"],
  ] as const)(
    "is not used before the owner has dealt with: %s",
    async (hint, flag) => {
      const { telegram } = app;
      const holder =
        flag === "has_main_web_app" ? telegram.self : telegram.group;
      Object.assign(holder, { [flag]: false });
      telegram.enterGroup(BOT_ID);
      await told(hint);
      expect(await chatOf("一")).toBe(OWNER);

      Object.assign(holder, { [flag]: true });
      telegram.write("/topics", { chat: telegram.group.id });
      await eventually(() =>
        telegram.messages.find(
          ({ chat_id, text }) =>
            chat_id === telegram.group.id && text.startsWith("✅"),
        ),
      );
      expect(await chatOf("二")).toBe(telegram.group.id);
    },
  );

  test("is not used while anybody else can read along", async () => {
    await join();
    app.telegram.enterGroup(STRANGER);
    await told("群里只能有你和我");
    expect(await chatOf("一")).toBe(OWNER);

    // Two members again, but the wrong two.
    app.telegram.leaveGroup(OWNER);
    app.telegram.write("/topics");
    await eventually(
      () =>
        privately().filter(({ text }) => text.includes("群里只能有你和我"))
          .length === 2,
    );
    expect(await chatOf("二")).toBe(OWNER);

    app.telegram.enterGroup(OWNER);
    app.telegram.leaveGroup(STRANGER);
    await eventually(
      () =>
        privately().filter(({ text }) => text.startsWith("✅ 短信")).length ===
        2,
    );
    expect(await chatOf("三")).toBe(app.telegram.group.id);
  });

  test("opens the Mini App from its General topic", async () => {
    await join();
    // What the command menu of a group sends.
    app.telegram.write("/start@test_sim_bot", { chat: app.telegram.group.id });
    const answer = await eventually(() =>
      app.telegram.messages.find(
        ({ chat_id, reply_markup }) =>
          chat_id === app.telegram.group.id && reply_markup,
      ),
    );
    expect(answer.message_thread_id).toBeUndefined();
    expect(answer.reply_markup?.inline_keyboard[0]?.[0]?.url).toBe(
      "https://t.me/test_sim_bot?startapp",
    );
  });

  test("is given up when the bot is removed", async () => {
    await join();
    app.telegram.leaveGroup(BOT_ID);
    await told("恢复发到这里");
    expect(await chatOf("一")).toBe(OWNER);
  });

  test("has to be the owner's", async () => {
    app.telegram.enterGroup(BOT_ID, STRANGER);
    app.telegram.write("/topics");
    await told("把我加进去");
    expect(await chatOf("一")).toBe(OWNER);
    expect(privately()).not.toContainEqual(
      expect.objectContaining({ text: stringContaining("✅ 短信") }),
    );
  });

  test("moves to the ID it gets when topics are turned on", async () => {
    const { group } = app.telegram;
    await join();
    const before = group.id;
    group.id = before - 1;
    app.telegram.send({ migrate_to_chat_id: group.id }, { chat: before });
    await eventually(
      () =>
        privately().filter(({ text }) => text.startsWith("✅ 短信")).length ===
        2,
    );
    expect(await chatOf("一")).toBe(group.id);
  });

  test("and its topics are still known after a restart", () =>
    withDirectory(async (dataDirectory) => {
      const before = await startHarness({ dataDirectory });
      const device = await before.phone();
      await join(before);
      await device.receiveSms({ content: "一" });
      await shown(BANK, "一", before);
      await before.stop();

      const { group } = before.telegram;
      const after = await startHarness({ dataDirectory, group });
      device.origin = after.origin;
      await device.receiveSms({ content: "二" });
      await shown(BANK, "二", after);
      expect(group.topics.size).toBe(1);
      expect(privately(after)).toEqual([]);
      await after.stop();
    }));
});

import { afterEach, beforeEach, describe, expect, test } from "bun:test";
import { FakeCaller } from "@server/testing/caller";
import {
  eventually,
  fastTiming,
  frameOf,
  type Harness,
  startHarness,
} from "@server/testing/harness";
import type { FakePhone } from "@server/testing/phone";

const callerTiming = { ringMs: 200, restartMs: 20, maxRestartMs: 40 };

let caller: FakeCaller;
let app: Harness;
let phone: FakePhone;

beforeEach(async () => {
  caller = new FakeCaller();
  app = await startHarness({ startCaller: caller.start, callerTiming });
  phone = await app.phone();
});

afterEach(() => app.stop());

const notice = (start: string) =>
  eventually(() =>
    app.telegram.messages.find(({ text }) => text.startsWith(start)),
  );
const actions = () =>
  phone.executed.flatMap(({ type, action }) =>
    type === "call_control" ? [action] : [],
  );

/** A call that makes the iPhone ring. */
const ring = async () => {
  const call = await phone.ring();
  const id = call.call_uuid;
  await eventually(() => caller.of("ring").some((ring) => ring.id === id));
  caller.tell({ type: "ringing", id });
  return { call, id, message: await notice("📞 来电") };
};

/** The owner picked up on the iPhone and both sides can talk. */
const talk = async () => {
  const { call, id, message } = await ring();
  const media = await phone.openMedia(call);
  caller.tell({ type: "accepted", id });
  await eventually(() => media.controls[0]?.action === "answer");
  media.status("answer_ok");
  media.status("active");
  await eventually(() => message.text.startsWith("📞 通话中"));
  return { call, id, message, media };
};

describe("an incoming call", () => {
  test("rings with the name of the caller while the chat stays quiet", async () => {
    const { id, message } = await ring();
    expect(caller.of("ring")).toEqual([
      {
        type: "ring",
        id,
        firstName: "+12125550199",
        lastName: "· SIM 1 T-Mobile",
      },
    ]);
    expect(message.disable_notification).toBe(true);
  });

  test("is answered from the iPhone, carries sound and ends from there", async () => {
    const { id, message, media } = await talk();

    caller.tell({ type: "audio", id, frame: frameOf(5) });
    await eventually(() => media.frames.length);
    media.play(frameOf(7));
    await eventually(() => caller.of("audio").length);
    expect(caller.of("audio")[0]).toMatchObject({ id, frame: frameOf(7) });

    caller.tell({ type: "ended", id, reason: "finished" });
    await eventually(() => actions().includes("end"));
    await eventually(() => message.text.startsWith("☎️ 通话结束"));
  });

  test("is rejected for good when declined on the iPhone", async () => {
    const { id, message } = await ring();
    caller.tell({ type: "ended", id, reason: "declined" });
    await eventually(() => actions().includes("reject"));
    await eventually(() => message.text.startsWith("🚫 已拒接"));
  });

  test("goes on ringing with a loud message when the iPhone is busy", async () => {
    const call = await phone.ring();
    await eventually(() => caller.of("ring").length);
    caller.tell({ type: "ended", id: call.call_uuid, reason: "busy" });
    const message = await notice("📞 来电");
    expect(message.disable_notification).toBe(false);
    await Bun.sleep(50);
    expect(actions()).toEqual([]);
  });

  test("does not wait forever for the iPhone to ring", async () => {
    await phone.ring();
    expect((await notice("📞 来电")).disable_notification).toBe(false);
    expect(caller.of("hangup")).toEqual([]);
  });

  test("stops ringing when it is dealt with elsewhere", async () => {
    const hungUp = (id: string) =>
      eventually(() => caller.of("hangup").some((hangup) => hangup.id === id));

    const missed = await ring();
    await phone.report(missed.call, "ended");
    await hungUp(missed.id);
    await eventually(() => missed.message.text.startsWith("📵 未接来电"));

    const rejected = await ring();
    app.telegram.press(`reject:${rejected.id}`);
    await hungUp(rejected.id);
    await phone.report(rejected.call, "ended");

    const byHand = await ring();
    await phone.report(byHand.call, "active");
    await hungUp(byHand.id);
    await eventually(() => byHand.message.text.includes("已在手机上接听"));
    caller.tell({ type: "ended", id: byHand.id, reason: "finished" });
    await Bun.sleep(50);
    expect(actions()).toEqual(["reject"]);
  });

  test("a second one is only announced, loudly", async () => {
    const first = await talk();
    await phone.ring("+12125550177");
    const second = await eventually(() =>
      app.telegram.messages.find(({ text }) => text.includes("+12125550177")),
    );
    expect(second.disable_notification).toBe(false);
    expect(caller.of("ring").map(({ id }) => id)).toEqual([first.id]);
  });

  test("leaves the iPhone when the phone has no sound to offer", async () => {
    const { call, id } = await ring();
    const media = await phone.openMedia(call);
    caller.tell({ type: "accepted", id });
    await eventually(() => media.controls.length);
    media.status("answer_unavailable", "audio_bridge_unavailable");
    await eventually(() => caller.of("hangup").length);
    await notice("⚠️ 手机的通话声音通道没有就绪，没有接听");
    expect(actions()).toEqual([]);
  });
});

describe("a call answered on the iPhone", () => {
  test("can move to the page, which also has the keys", async () => {
    const { id, media } = await talk();
    const page = app.page();
    await page.connect();
    await eventually(() => page.of("ready").length);

    page.send({ type: "call.dtmf", id, digit: "1" });
    await eventually(() => phone.executed.some(({ type }) => type === "dtmf"));
    expect(caller.of("hangup")).toEqual([]);

    page.send({ type: "call.join", id });
    await eventually(() => caller.of("hangup").length);
    caller.tell({ type: "ended", id, reason: "finished" });
    page.speak(frameOf(9));
    await eventually(() => media.frames.length);
    expect(actions()).toEqual([]);
  });

  test("waits for the page when Telegram loses it, then ends", async () => {
    const { id } = await talk();
    caller.tell({ type: "ended", id, reason: "lost" });
    const warning = await notice("⚠️ Telegram 通话断了");
    expect(warning.reply_markup?.inline_keyboard[0]?.[0]?.web_app?.url).toBe(
      `https://sim.example.com/?call=${id}`,
    );
    expect(actions()).toEqual([]);
    await eventually(
      () => actions().includes("end"),
      fastTiming.clientGraceMs + 1_000,
    );
  });

  test("ends when the iPhone falls silent without hanging up", async () => {
    const { id } = await talk();
    caller.tell({ type: "audio", id, frame: frameOf(0) });
    await eventually(
      () => actions().includes("end"),
      fastTiming.clientGraceMs + 1_000,
    );
    expect(caller.of("hangup")).toHaveLength(1);
  });
});

describe("the process of the second account", () => {
  test("is started again, and the chat rings meanwhile", async () => {
    await eventually(() => caller.starts === 1);
    caller.tell({ type: "exit" });
    await phone.ring();
    expect((await notice("📞 来电")).disable_notification).toBe(false);
    await eventually(() => caller.starts === 2);
  });

  test("takes a call it was carrying down with it, but not the phone's", async () => {
    await talk();
    caller.tell({ type: "exit" });
    await notice("⚠️ Telegram 通话断了");
  });

  test("tells the owner once that it has to log in", async () => {
    const broken = new FakeCaller({ type: "trouble", trouble: "login" });
    const other = await startHarness({
      startCaller: broken.start,
      callerTiming,
    });
    for (let start = 1; start < 4; start++) {
      await eventually(() => broken.starts === start);
      await Bun.sleep(5);
      broken.tell({ type: "exit" });
    }
    await eventually(() => broken.starts === 4);
    const complaints = other.telegram.messages.filter(({ text }) =>
      text.startsWith("⚠️ 小号没有登录"),
    );
    expect(complaints).toHaveLength(1);
    await other.stop();
    expect(broken.stopped).toBe(true);
  });
});

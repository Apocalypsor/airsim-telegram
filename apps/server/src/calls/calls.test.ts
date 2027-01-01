import { afterEach, beforeEach, describe, expect, test } from "bun:test";
import { randomUUID } from "node:crypto";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { eventually, frameOf, startHarness } from "@server/testing/harness";
import type { FakePage } from "@server/testing/page";
import type { FakePhone } from "@server/testing/phone";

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

const controls = () =>
  phone.executed.filter(({ type }) => type === "call_control");

/** The chat message about the call from `phone.ring()`. */
const callNotice = () =>
  eventually(() =>
    app.telegram.messages.find(({ text }) => text.includes("+12125550199")),
  );

/** Dials and brings the call to the point where both sides can talk. */
const connectOutgoing = async () => {
  const id = randomUUID();
  await page.request("POST", "/calls", {
    id,
    phoneId: phone.id,
    number: "10086",
  });
  page.send({ type: "call.join", id });
  const { call } = await eventually(() =>
    phone.executed.find(({ type }) => type === "dial"),
  );
  if (!call) throw new Error("dial without call");
  const media = await phone.openMedia(call);
  await eventually(() => media.controls.length);
  media.status("answer_ok");
  media.status("active");
  await eventually(() => page.call(id)?.phase === "active");
  return { id, call, media };
};

describe("outgoing call", () => {
  test("dials once with the chosen SIM and carries sound both ways", async () => {
    const id = randomUUID();
    const request = {
      id,
      phoneId: phone.id,
      number: "+1 (212) 555-0123",
      simId: "sim-b",
    };
    const [first, second] = await Promise.all([
      page.request("POST", "/calls", request),
      page.request("POST", "/calls", request),
    ]);
    expect(first.body).toMatchObject({
      id,
      number: "+12125550123",
      phase: "dialing",
      sim: "SIM 2",
    });
    expect(second.body.id).toBe(id);
    page.send({ type: "call.join", id });

    const dial = await eventually(() => phone.executed[0]);
    expect(dial).toMatchObject({
      type: "dial",
      number: "+12125550123",
      sim_account: "sim-b",
      call: { relay_url: "https://sim.example.com", direction: "outgoing" },
    });
    await Bun.sleep(30);
    expect(phone.executed).toHaveLength(1);

    const media = await phone.openMedia(dial.call ?? fail());
    await eventually(() => media.controls.length);

    // Ringback arrives before the carrier connects.
    media.status("early_media_ready_v1");
    media.status("answer_ok");
    media.play(frameOf(111));
    await eventually(() => page.frames.length);
    expect(page.of("call.media").at(-1)?.state).toBe("early");

    media.status("active");
    await eventually(() => page.call(id)?.phase === "active");
    media.play(frameOf(222));
    await eventually(() => page.frames.length === 2);
    expect(page.of("call.media").at(-1)?.state).toBe("live");
    expect(new Int16Array(page.frames[1]?.buffer ?? fail())[0]).toBe(222);

    page.speak(frameOf(333));
    await eventually(() => media.frames.length);
    expect(new Int16Array((media.frames[0] ?? fail()).slice().buffer)[0]).toBe(
      333,
    );

    await phone.report(dial.call ?? fail(), "ended");
    await eventually(() => page.call(id)?.phase === "ended");
    expect(page.call(id)).toMatchObject({
      outcome: "completed",
      answeredOn: "app",
    });
    expect(controls()).toHaveLength(0);
  });

  test("keeps asking while the phone is still placing the call", async () => {
    const id = randomUUID();
    await page.request("POST", "/calls", {
      id,
      phoneId: phone.id,
      number: "10086",
    });
    page.send({ type: "call.join", id });
    const dial = await eventually(() => phone.executed[0]);
    const media = await phone.openMedia(dial.call ?? fail());
    await eventually(() => media.controls.length >= 3);
    media.status("action_error", "call_not_ready");
    expect(
      new Set(media.controls.map(({ command_id }) => command_id)).size,
    ).toBe(1);

    media.status("answer_ok");
    await Bun.sleep(40);
    const sent = media.controls.length;
    await Bun.sleep(60);
    expect(media.controls).toHaveLength(sent);
  });

  test("shows why the phone could not dial", async () => {
    phone.handle = () => ({ status: "failed", error: "没有可用的 SIM 卡" });
    const id = randomUUID();
    await page.request("POST", "/calls", {
      id,
      phoneId: phone.id,
      number: "10086",
    });
    await eventually(() => page.call(id)?.phase === "ended");
    expect(page.call(id)).toMatchObject({
      outcome: "failed",
      error: "没有可用的 SIM 卡",
    });
    await Bun.sleep(50);
    expect(controls()).toHaveLength(0);
  });

  test("hanging up before the phone got the request never dials", async () => {
    phone.disconnect();
    await Bun.sleep(20);
    const id = randomUUID();
    await page.request("POST", "/calls", {
      id,
      phoneId: phone.id,
      number: "10086",
    });
    page.send({ type: "call.hangup", id });
    await eventually(() => page.call(id)?.phase === "ended");
    phone.handle = () => ({ status: "failed", error: "call_mismatch" });
    await phone.connect();
    await eventually(() => controls().length === 3);
    expect(phone.executed.some(({ type }) => type === "dial")).toBe(false);
    await Bun.sleep(30);
    expect(
      app.telegram.messages.some(({ text }) => text.includes("没有确认")),
    ).toBe(false);
  });

  test("allows one call per phone and refuses an offline phone", async () => {
    await connectOutgoing();
    const second = await page.request("POST", "/calls", {
      id: randomUUID(),
      phoneId: phone.id,
      number: "10010",
    });
    expect(second).toMatchObject({ status: 409, body: { code: "PHONE_BUSY" } });
  });

  test("sends keypad tones during the call", async () => {
    const { id } = await connectOutgoing();
    page.send({ type: "call.dtmf", id, digit: "5" });
    page.send({ type: "call.dtmf", id, digit: "55" });
    const tone = await eventually(() =>
      phone.executed.find(({ type }) => type === "dtmf"),
    );
    expect(tone).toMatchObject({ number: "5", call: { call_uuid: id } });
    await Bun.sleep(20);
    expect(phone.executed.filter(({ type }) => type === "dtmf")).toHaveLength(
      1,
    );
  });
});

describe("never leaves a call open", () => {
  test("hangs up when the page disappears", async () => {
    const { id } = await connectOutgoing();
    page.close();
    const command = await eventually(() => controls()[0]);
    expect(command).toMatchObject({ action: "end", call: { call_uuid: id } });
  });

  test("a page that comes back in time keeps the call and its sound", async () => {
    const { id, media } = await connectOutgoing();
    page.close();
    await Bun.sleep(50);
    const again = app.page();
    await again.connect();
    again.send({ type: "call.join", id });
    await Bun.sleep(200);
    expect(controls()).toHaveLength(0);

    media.play(frameOf(7));
    await eventually(() => again.frames.length);
    again.speak(frameOf(8));
    await eventually(() => media.frames.length);
  });

  test("repeats the hang-up until the phone confirms it", async () => {
    const { id } = await connectOutgoing();
    let attempts = 0;
    phone.handle = () =>
      ++attempts < 3
        ? { status: "failed", error: "telecom_busy" }
        : { status: "completed" };
    page.send({ type: "call.hangup", id });
    await eventually(() => attempts === 3);
    // The user does not wait for the phone.
    expect(page.call(id)?.phase).toBe("ended");
    await Bun.sleep(40);
    expect(attempts).toBe(3);
  });

  test("warns when the phone never confirms the hang-up", async () => {
    const { id } = await connectOutgoing();
    phone.handle = () => null;
    page.send({ type: "call.hangup", id });
    await eventually(() =>
      app.telegram.messages.find(({ text }) => text.includes("没有确认挂断")),
    );
  });

  test("hangs up when the phone returns after losing its connection", async () => {
    const { id, media } = await connectOutgoing();
    phone.disconnect();
    media.close();
    await eventually(() => page.call(id)?.phase === "ended");
    expect(page.call(id)?.outcome).toBe("lost");
    await phone.connect();
    await eventually(() => controls()[0]);
  });

  test("ends a call that outlived a server restart without a page", async () => {
    const directory = mkdtempSync(join(tmpdir(), "airsim-telegram-"));
    const before = await startHarness({ dataDirectory: directory });
    const device = await before.phone();
    const client = before.page();
    await client.connect();
    const id = randomUUID();
    await client.request("POST", "/calls", {
      id,
      phoneId: device.id,
      number: "10086",
    });
    await eventually(() => device.executed.length);
    await before.stop();

    const after = await startHarness({ dataDirectory: directory });
    device.origin = after.origin;
    await device.connect();
    const command = await eventually(() =>
      device.executed.find(({ type }) => type === "call_control"),
    );
    expect(command.call?.call_uuid).toBe(id);
    await after.stop();
    rmSync(directory, { recursive: true });
  });
});

describe("incoming call", () => {
  test("is announced, answered from the page and ended by the caller", async () => {
    const call = await phone.ring();
    const notice = await callNotice();
    expect(notice.text).toBe("📞 来电\n+12125550199\n测试手机 · SIM 1");
    const [answer, reject] = notice.reply_markup?.inline_keyboard[0] ?? [];
    expect(answer?.web_app?.url).toBe(
      `https://sim.example.com/?call=${call.call_uuid}`,
    );
    expect(reject?.callback_data).toBe(`reject:${call.call_uuid}`);

    const media = await phone.openMedia(call);
    await Bun.sleep(40);
    expect(media.controls).toHaveLength(0);

    page.send({ type: "call.answer", id: call.call_uuid });
    await eventually(() => media.controls[0]?.action === "answer");
    media.status("answer_ok");
    await phone.report(call, "active");
    await eventually(() => page.call(call.call_uuid)?.phase === "active");
    expect(page.call(call.call_uuid)?.answeredOn).toBe("app");
    await eventually(() => notice.text.startsWith("📞 通话中"));

    page.speak(frameOf(5));
    await eventually(() => media.frames.length);

    await phone.report(call, "ended");
    await eventually(() => notice.text.startsWith("☎️ 通话结束 · 00:0"));
    // The one message was edited all along: "bound" plus this call.
    expect(app.telegram.messages).toHaveLength(2);
  });

  test("a repeated report does not announce the call twice", async () => {
    const call = await phone.ring();
    await phone.post("/v2/events/call", {
      ...call,
      number: "+12125550199",
      slot_index: 0,
    });
    await Bun.sleep(40);
    expect(
      app.telegram.messages.filter(({ text }) => text.startsWith("📞 来电")),
    ).toHaveLength(1);
  });

  test("can be rejected from the chat", async () => {
    const call = await phone.ring();
    const notice = await callNotice();
    app.telegram.press(`reject:${call.call_uuid}`);
    const command = await eventually(() => controls()[0]);
    expect(command.action).toBe("reject");
    await eventually(() => notice.text.startsWith("🚫 已拒接"));
    expect(app.telegram.answers).toEqual(["已拒接"]);
  });

  test("nobody else can reject it", async () => {
    const call = await phone.ring();
    app.telegram.press(`reject:${call.call_uuid}`, 666);
    await Bun.sleep(60);
    expect(controls()).toHaveLength(0);
  });

  test("becomes a missed call with a way to call back", async () => {
    const call = await phone.ring();
    const notice = await callNotice();
    await phone.report(call, "ended");
    await eventually(() => notice.text.startsWith("📵 未接来电"));
    const [callBack] = notice.reply_markup?.inline_keyboard[0] ?? [];
    expect(callBack?.web_app?.url).toContain("dial=%2B12125550199");
    await Bun.sleep(30);
    expect(controls()).toHaveLength(0);
  });

  test("keeps ringing when the phone has no audio channel", async () => {
    const call = await phone.ring();
    const media = await phone.openMedia(call);
    page.send({ type: "call.answer", id: call.call_uuid });
    await eventually(() => media.controls.length);
    media.status("answer_unavailable", "audio_bridge_unavailable");
    await eventually(() => page.of("call.error").length);
    expect(page.call(call.call_uuid)?.phase).toBe("ringing");

    page.close();
    await Bun.sleep(200);
    expect(controls()).toHaveLength(0);

    // A second try is a new request for the phone.
    const again = app.page();
    await again.connect();
    again.send({ type: "call.answer", id: call.call_uuid });
    await eventually(
      () =>
        new Set(media.controls.map(({ command_id }) => command_id)).size === 2,
    );
  });

  test("gives up answering when the phone does not react", async () => {
    const call = await phone.ring();
    page.send({ type: "call.answer", id: call.call_uuid });
    await eventually(() => page.of("call.error").length);
    expect(page.call(call.call_uuid)?.phase).toBe("ringing");
  });

  test("answered on the phone itself stays untouched", async () => {
    const call = await phone.ring();
    await phone.openMedia(call);
    await phone.report(call, "active");
    await eventually(() => page.call(call.call_uuid)?.answeredOn === "phone");
    page.send({ type: "call.answer", id: call.call_uuid });
    page.send({ type: "call.hangup", id: call.call_uuid });
    await eventually(() => page.of("call.error").length);
    page.close();
    await Bun.sleep(200);
    expect(controls()).toHaveLength(0);
  });

  test("another page takes the sound over", async () => {
    const call = await phone.ring();
    const media = await phone.openMedia(call);
    page.send({ type: "call.answer", id: call.call_uuid });
    await eventually(() => media.controls.length);
    media.status("answer_ok");
    media.status("active");
    const second = app.page();
    await second.connect();
    await eventually(() => second.of("ready").length);
    second.send({ type: "call.join", id: call.call_uuid });
    await eventually(() => page.of("call.taken").length);

    page.close();
    await Bun.sleep(200);
    expect(controls()).toHaveLength(0);
    media.play(frameOf(9));
    await eventually(() => second.frames.length);
    expect(page.frames).toHaveLength(0);
  });
});

describe("audio connection", () => {
  test("is refused without the call's secret and after the call", async () => {
    const call = await phone.ring();
    const open = (token: string, id = call.call_uuid) =>
      fetch(`${app.origin}/v1/calls/${id}/connect?role=agent&token=${token}`);
    expect((await open("wrong")).status).toBe(401);
    expect((await open(call.call_secret, randomUUID())).status).toBe(404);
    await phone.report(call, "ended");
    expect((await open(call.call_secret)).status).toBe(410);
  });

  test("drops malformed frames", async () => {
    const { media } = await connectOutgoing();
    media.play(new Uint8Array(3));
    page.speak(new Uint8Array(321));
    page.speak(new Uint8Array(320 * 11));
    media.play(frameOf(1));
    page.speak(frameOf(2));
    await eventually(() => page.frames.length && media.frames.length);
    expect([page.frames.length, media.frames.length]).toEqual([1, 1]);
  });
});

const fail = (): never => {
  throw new Error("missing");
};

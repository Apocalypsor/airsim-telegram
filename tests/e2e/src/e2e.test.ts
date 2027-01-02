import { afterAll, afterEach, beforeAll, expect, test } from "bun:test";
import { mkdirSync, rmSync } from "node:fs";
import { join, resolve } from "node:path";
import { startFakeTelegram } from "@server/testing/telegram";
import type { Page } from "playwright";
import { Android, startEmulator } from "./android";
import { startAudioBridge } from "./audio-bridge";
import { hears, speakerPitch, startBrowser } from "./browser";
import { OWNER, startServer } from "./server";
import { createCertificates, startTlsProxy } from "./tls";
import { CALLER_HZ, loudness, MICROPHONE_HZ, toneShare } from "./tone";
import { until } from "./until";

/**
 * The real Android app in an emulator, the real server and the real Mini App in
 * a browser. Only Telegram's servers and the modem's voice path are replaced.
 * The tests build on each other and run in order.
 */

const WEB_PORT = 8443;
const AUDIO_PORT = 7580;
const ORIGIN = `https://localhost:${WEB_PORT}`;
const PERSON = "5550199";
const COMPANY = "5550123";

const artifacts = resolve(import.meta.dir, "../artifacts");
const cache = resolve(import.meta.dir, "../.cache");
const apk = resolve(
  process.env.E2E_APK ??
    join(import.meta.dir, "../../../apps/android/build/apk/telesim-debug.apk"),
);

let telegram: ReturnType<typeof startFakeTelegram>;
let bridge: ReturnType<typeof startAudioBridge>;
let server: Awaited<ReturnType<typeof startServer>>;
let proxy: ReturnType<typeof startTlsProxy>;
let emulator: Awaited<ReturnType<typeof startEmulator>>;
let browser: Awaited<ReturnType<typeof startBrowser>>;
let android: Android;
let page: Page;

beforeAll(async () => {
  for (const directory of [artifacts, cache]) {
    rmSync(directory, { recursive: true, force: true });
    mkdirSync(directory, { recursive: true });
  }

  const certificates = await createCertificates(join(cache, "tls"));
  telegram = startFakeTelegram(OWNER);
  bridge = startAudioBridge();
  server = await startServer({
    directory: cache,
    publicUrl: ORIGIN,
    telegramUrl: telegram.url,
  });
  proxy = startTlsProxy(certificates, () => server.port());
  browser = await startBrowser(cache, `https://localhost:${proxy.port}`);
  emulator = await startEmulator(cache);
  android = new Android(emulator.serial);
  await android.prepare({
    apk,
    ca: certificates.ca,
    ports: { [WEB_PORT]: proxy.port, [AUDIO_PORT]: bridge.port },
  });
}, 600_000);

afterAll(async () => {
  await Bun.write(
    join(artifacts, "logcat.txt"),
    await android?.log().catch(String),
  );
  await browser?.stop();
  await emulator?.stop();
  proxy?.stop();
  await server?.stop();
  bridge?.stop();
  telegram?.stop();
  await Bun.write(
    join(artifacts, "server.log"),
    await Bun.file(join(cache, "server.log"))
      .text()
      .catch(() => ""),
  );
}, 60_000);

let finished = 0;
afterEach(async () => {
  const prefix = join(artifacts, String(++finished).padStart(2, "0"));
  await browser?.screenshots(prefix);
  await android?.screenshot(`${prefix}-phone.png`).catch(() => {});
});

/** Nothing else can work, or is worth waiting for, without a bound phone. */
let bound = false;
const step = (name: string, run: () => Promise<void>) =>
  test(name, async () => {
    if (!bound) throw new Error("手机没有绑定成功，跳过");
    await run();
  }, 180_000);

const notice = (start: string, after = 0) =>
  until(`Telegram 收到“${start}”`, () =>
    telegram.messages.slice(after).find(({ text }) => text.startsWith(start)),
  );
const idle = () =>
  until("手机挂断", async () => (await android.callState()) === "idle");
const button = (name: string, on = page) =>
  on.getByRole("button", { name, exact: true });
const appears = (text: string | RegExp, on = page, timeout = 30_000) =>
  on.getByText(text).first().waitFor({ timeout });

/** Both directions carry their own tone and nothing of the other. */
const expectConversation = async (on = page) => {
  await hears(on, CALLER_HZ);
  await until("对方听到麦克风的声音", async () => {
    const heard = await bridge.listen(1_000);
    return (
      heard.length > 6_000 &&
      toneShare(heard, MICROPHONE_HZ, 8_000) > 0.3 &&
      toneShare(heard, CALLER_HZ, 8_000) < 0.05
    );
  });
};

const dial = async (number: string) => {
  await page.getByRole("tab", { name: "电话" }).click();
  await button("拨号键盘").click();
  await page.getByLabel("号码").fill(number);
  await button("拨号").click();
};

const ring = async () => {
  const before = telegram.messages.length;
  await android.carrierCalls(PERSON);
  const message = await notice("📞 来电", before);
  const url = new URL(
    message.reply_markup?.inline_keyboard[0]?.[0]?.web_app?.url ?? "",
  );
  return { message, path: url.pathname + url.search };
};

test("绑定：配对码错误时说明原因，正确时绑定成功", async () => {
  telegram.write("/pair");
  const { text } = await notice("在安卓手机");
  const code = /配对码：(\d{4}) (\d{4})/.exec(text)?.slice(1).join("") ?? "";
  expect(text).toContain(`服务器地址：localhost:${WEB_PORT}`);

  const link = (value: string) =>
    `telesim://pair?server=${encodeURIComponent(ORIGIN)}&code=${value}`;
  await android.open(link("00000000"));
  await android.tap("绑定");
  await until("提示配对码错误", () => android.find("配对码不对"));

  await android.open(link(code));
  await android.tap("绑定");
  await until("手机显示已绑定", () => android.find("已绑定 @test_sim_bot"));
  await notice("✅ 已绑定");
  bound = true;
}, 180_000);

step("小程序显示手机在线，陌生人进不来", async () => {
  page = await browser.open("/");
  await page.getByRole("tab", { name: "手机" }).click();
  await appears("在线");

  const stranger = await browser.open("/", 666);
  await appears(/重新打开|没有权限/, stranger);
  await browser.close(stranger);
});

step("在手机上改 SIM 卡名称和号码，小程序马上跟着变", async () => {
  await android.tap("返回");
  // The emulator has no Shizuku, and the app reminds its owner about that.
  await android.tap("稍后");
  await android.tap("设置");
  await android.tap("SIM 卡名称和号码");
  await android.scrollTo("SIM 1 · ");
  await android.fill("SIM 卡名称", "Main");
  await android.fill("SIM 卡号码", "+1 212 555 0188");
  await android.tap("保存");

  // Less than the two minutes between heartbeats.
  await appears(/^SIM 1 Main$/);
  await appears(/^\+1 212 555 0188$/);
});

step("收短信：推送到 Telegram，也出现在小程序", async () => {
  await android.carrierSms(PERSON, "验证码 482913，请勿泄露");
  const message = await notice("💬");
  expect(message.text).toContain("验证码 482913，请勿泄露");
  expect(message.reply_markup?.inline_keyboard[0]?.[0]?.copy_text?.text).toBe(
    "482913",
  );

  await page.getByRole("tab", { name: "短信" }).click();
  await appears("验证码 482913，请勿泄露");
});

step("发短信：小程序里写，手机真的发出去", async () => {
  await page.getByText("验证码 482913，请勿泄露").first().click();
  await page.getByLabel("短信内容").fill("收到，谢谢");
  await button("发送").click();
  await appears("已发送");
  await until("手机发出短信", async () =>
    (await android.sentSms()).includes("收到，谢谢"),
  );
});

step("直接回复 Telegram 消息也能回短信", async () => {
  const message = await notice("💬");
  const reply = telegram.write("马上到", { replyTo: message.message_id });
  await until("机器人确认已发出", () => telegram.reactions.get(reply) === "👍");
  await until("手机发出短信", async () =>
    (await android.sentSms()).includes("马上到"),
  );
  await appears("马上到");
});

step("在手机上打开会话，写一条短信发出去", async () => {
  await android.tap("返回");
  await android.tap("短信");
  await android.tap(PERSON);
  await android.fill("短信内容", "On my way");
  await android.tap("发送");
  await until("手机发出短信", async () =>
    (await android.sentSms()).includes("On my way"),
  );
  await until("会话里显示已发送", () => android.find("已发送"));
});

step("拨出：双向有声音，静音、按键、挂断都有效", async () => {
  await page.goBack().catch(() => {});
  await dial(COMPANY);
  await appears(/^\d{2}:\d{2}$/);
  await expectConversation();

  await button("静音").click();
  await until("静音后对方听不到", async () => {
    const heard = await bridge.listen(1_000);
    return heard.length > 6_000 && loudness(heard) < 5;
  });
  await button("取消静音").click();
  await expectConversation();

  await button("键盘").click();
  await button("5").click();
  await until("手机向运营商发出按键音", async () =>
    (await android.shell("dumpsys telecom")).includes("START_DTMF"),
  );
  await button("键盘").click();

  await button("挂断").click();
  await idle();
});

step("网络断开几秒后，通话和声音自己恢复", async () => {
  await dial(COMPANY);
  await expectConversation();
  proxy.cut();
  await appears("正在重新连接");
  await Bun.sleep(4_000);
  expect(await android.callState()).toBe("busy");
  proxy.restore();
  await expectConversation();
});

step("服务端重启后，通话和声音自己恢复", async () => {
  await server.restart();
  await expectConversation();
  await android.pressEndCall();
  await idle();
  await appears(/通话结束|已结束/);
});

step("来电：点开消息接听，对方挂断后结束", async () => {
  const { message, path } = await ring();
  const caller = await browser.open(path);
  await appears(PERSON, caller);
  await button("接听", caller).click();
  await appears(/^\d{2}:\d{2}$/, caller);
  await expectConversation(caller);
  await until("消息显示通话中", () => message.text.startsWith("📞 通话中"));

  await android.carrierHangsUp(PERSON);
  await until("消息显示通话结束", () => message.text.startsWith("☎️ 通话结束"));
  await appears(/通话结束|已结束/, caller);
  await idle();
  await browser.close(caller);
});

step("来电：在聊天里直接拒接", async () => {
  const { message } = await ring();
  const data = message.reply_markup?.inline_keyboard[0]?.[1]?.callback_data;
  telegram.press(data ?? "");
  await idle();
  await until("消息显示已拒接", () => message.text.startsWith("🚫 已拒接"));
});

step("在手机上接起来的电话，远程挂不断", async () => {
  const { message } = await ring();
  const data = message.reply_markup?.inline_keyboard[0]?.[1]?.callback_data;
  await android.tap("接听");
  await until("消息显示已在手机上接听", () =>
    message.text.startsWith("📞 已在手机上接听"),
  );

  const before = telegram.answers.length;
  telegram.press(data ?? "");
  await until("拒接按钮有回应", () => telegram.answers.length > before);
  // A hang-up would have arrived by then.
  await Bun.sleep(3_000);
  expect(await android.callState()).toBe("busy");

  await android.tap("挂断");
  await idle();
});

step("来电：没接到变成未接，可以回拨", async () => {
  const { message } = await ring();
  await android.carrierHangsUp(PERSON);
  await until("消息显示未接", () => message.text.startsWith("📵 未接来电"));
  expect(message.reply_markup?.inline_keyboard[0]?.[0]?.text).toBe("回拨");
});

step("声音通道不可用时不接听，电话继续响", async () => {
  await android.unforward(AUDIO_PORT);
  const { path } = await ring();
  const caller = await browser.open(path);
  await button("接听", caller).click();
  await appears(/声音通道没有就绪/, caller);
  expect(await android.callState()).toBe("ringing");

  await android.forward(AUDIO_PORT, bridge.port);
  await android.carrierHangsUp(PERSON);
  await idle();
  await browser.close(caller);
});

step("误关页面：20 秒后自动挂断，不会一直占线", async () => {
  const { path } = await ring();
  const caller = await browser.open(path);
  await button("接听", caller).click();
  await expectConversation(caller);
  await browser.close(caller);

  await Bun.sleep(10_000);
  expect(await android.callState()).toBe("busy");
  await idle();
});

step("通话中刷新页面，能回到同一通电话", async () => {
  const { message, path } = await ring();
  const first = await browser.open(path);
  await button("接听", first).click();
  await expectConversation(first);
  await browser.close(first);

  const back = new URL(
    message.reply_markup?.inline_keyboard[0]?.[0]?.web_app?.url ?? "",
  );
  const second = await browser.open(back.pathname + back.search);
  await button("回到通话", second).click();
  await expectConversation(second);
  expect(await speakerPitch(second)).toBeGreaterThan(0);

  await button("挂断", second).click();
  await idle();
  await browser.close(second);
});

step("解除绑定后手机立刻断开", async () => {
  await page.getByRole("tab", { name: "手机" }).click();
  await button("解除绑定").click();
  await page
    .getByRole("alertdialog")
    .getByRole("button", { name: "解除绑定" })
    .click();
  await appears(/还没有绑定|绑定手机/);
  await android.tap("返回");
  await android.tap("状态");
  await until(
    "手机显示已被解除绑定",
    () => android.find("已在 Telegram 端解除绑定"),
    120_000,
  );
});

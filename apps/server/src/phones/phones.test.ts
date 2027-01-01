import { afterEach, beforeEach, describe, expect, test } from "bun:test";
import { PairingCodes } from "@server/phones/pairing";
import {
  BOT_TOKEN,
  eventually,
  type Harness,
  OWNER,
  startHarness,
} from "@server/testing/harness";
import { FakePage } from "@server/testing/page";
import { FakePhone } from "@server/testing/phone";
import { signInitData } from "@server/testing/telegram";
import type { Phone, Thread } from "@server/types";

let app: Harness;

beforeEach(async () => {
  app = await startHarness();
});

afterEach(() => app.stop());

const session = async () =>
  (
    await app
      .page()
      .request<{ phones: Phone[]; botUsername: string }>("GET", "/session")
  ).body;

describe("pairing", () => {
  test("the bot hands out a code that binds a phone once", async () => {
    app.telegram.write("/pair");
    const message = await eventually(() =>
      app.telegram.messages.find(({ text }) => text.includes("配对码")),
    );
    expect(message.text).toContain("服务器地址：sim.example.com");
    const code = message.reply_markup?.inline_keyboard[0]?.[0]?.copy_text?.text;
    expect(code).toMatch(/^\d{8}$/);

    const phone = new FakePhone(app.origin);
    const response = await phone.pair(code ?? "");
    expect(response.status).toBe(200);
    await eventually(() =>
      app.telegram.messages.find(({ text }) => text.startsWith("✅ 已绑定")),
    );

    const again = await new FakePhone(app.origin).pair(code ?? "");
    expect(again.status).toBe(404);
    expect(await again.json()).toEqual({ error: "invalid_code" });
  });

  test("reports what the phone told about itself", async () => {
    await app.phone();
    const { phones, botUsername } = await session();
    expect(botUsername).toBe("test_sim_bot");
    expect(phones).toMatchObject([
      {
        name: "测试手机",
        model: "motorola moto g",
        online: true,
        battery: { percent: 81, charging: true },
        sims: [
          { id: "sim-a", slot: 0, carrier: "T-Mobile", signal: 3 },
          { id: "sim-b", slot: 1, signal: null, defaultSms: true },
        ],
      },
    ]);
  });

  test("binding the same phone again replaces its secret and keeps history", async () => {
    const phone = await app.phone();
    await phone.receiveSms();
    const { id, secret } = phone;

    const { body } = await app
      .page()
      .request<{ code: string }>("POST", "/pairings");
    await phone.pair(body.code);
    expect(phone.id).toBe(id);
    expect(phone.secret).not.toBe(secret);
    expect((await phone.heartbeat()).status).toBe(202);
    phone.secret = secret;
    expect((await phone.heartbeat()).status).toBe(401);

    const threads = await app.page().request<Thread[]>("GET", "/threads");
    expect(threads.body).toHaveLength(1);
  });

  test("an unbound phone is cut off at once", async () => {
    const phone = await app.phone();
    const page = app.page();
    await page.connect();
    await eventually(() => page.of("ready").length);
    await page.request("DELETE", `/phones/${phone.id}`);
    await eventually(() => page.of("phone.removed").length);
    expect((await phone.heartbeat()).status).toBe(401);
    expect(phone.connect()).rejects.toThrow();
    expect((await session()).phones).toEqual([]);
    expect((await page.request<Thread[]>("GET", "/threads")).body).toEqual([]);
  });

  test("codes expire and guessing is stopped", () => {
    let now = 0;
    const codes = new PairingCodes(() => now);
    const { code } = codes.create();
    now = 10 * 60_000;
    expect(() => codes.redeem(code)).toThrow("配对码不对或已过期");

    // Guessing while there is nothing to guess does not lock the owner out.
    for (let attempt = 0; attempt < 2000; attempt++)
      expect(() => codes.redeem("wrong")).toThrow("配对码不对");

    const fresh = codes.create().code;
    for (let attempt = 0; attempt < 1000; attempt++)
      expect(() => codes.redeem("wrong")).toThrow("配对码不对");
    expect(() => codes.redeem(fresh)).toThrow("尝试次数过多");
    now += 11 * 60_000;
    expect(() => codes.redeem(codes.create().code)).not.toThrow();
  });
});

describe("only the owner", () => {
  const status = (initData: string) =>
    new FakePage(app.origin, initData)
      .request("GET", "/session")
      .then((response) => response.status);

  test("may use the page's interface", async () => {
    const valid = signInitData(OWNER, BOT_TOKEN);
    const yesterday = Math.floor(Date.now() / 1000) - 25 * 60 * 60;
    const tampered = new URLSearchParams(valid);
    tampered.set("user", JSON.stringify({ id: OWNER, first_name: "X" }));

    expect(await status(valid)).toBe(200);
    expect(await status(signInitData(666, BOT_TOKEN))).toBe(401);
    expect(await status(signInitData(OWNER, "42:other"))).toBe(401);
    expect(await status(signInitData(OWNER, BOT_TOKEN, yesterday))).toBe(401);
    expect(await status(tampered.toString())).toBe(401);
    expect(await status("")).toBe(401);
    expect((await fetch(`${app.origin}/api/session`)).status).toBe(401);
  });

  test("may open the live connection", async () => {
    const stranger = app.page(666);
    await stranger.connect();
    await eventually(() => stranger.closeCode);
    expect(stranger.closeCode).toBe(4401);
    expect(stranger.events).toEqual([]);
  });

  test("gets answers from the bot", async () => {
    app.telegram.write("/pair", { from: 666 });
    app.telegram.write("/start");
    await eventually(() => app.telegram.messages.length);
    await Bun.sleep(50);
    expect(app.telegram.messages).toHaveLength(1);
    expect(app.telegram.messages[0]?.text).toContain("还没有绑定手机");
  });
});

test("the phone interface rejects a wrong secret everywhere", async () => {
  const phone = await app.phone();
  phone.secret = "wrong";
  const replies = await Promise.all([
    phone.post("/v1/devices/register", {}),
    phone.heartbeat(),
    phone.receiveSms(),
    phone.post("/v2/commands/pull", {}),
    phone.post("/v2/commands/complete", {}),
  ]);
  expect(replies.map(({ status }) => status)).toEqual([
    401, 401, 401, 401, 401,
  ]);
});

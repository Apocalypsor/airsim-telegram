import { afterEach, beforeEach, describe, expect, jest, test } from "bun:test";
import { type AppDatabase, openDatabase } from "@server/db/client";
import { Events } from "@server/events";
import { CommandQueue } from "@server/phones/commands";
import { PhoneService } from "@server/phones/service";
import { backText, lostText } from "@server/telegram/text";
import { eventually, startHarness } from "@server/testing/harness";
import type { Phone } from "@server/types";

const MINUTE = 60_000;

describe("a phone that stays away", () => {
  const socket = { send: () => {}, close: () => {} };
  let database: AppDatabase;
  let commands: CommandQueue;
  let phones: PhoneService;
  let notices: string[];

  const start = () => {
    const events = new Events();
    commands = new CommandQueue();
    phones = new PhoneService(database.orm, commands, events);
    events.on("phoneLost", ({ name }, awayMs) => {
      notices.push(`${name} lost for ${Math.round(awayMs / MINUTE)}`);
    });
    events.on("phoneBack", ({ name }, awayMs) => {
      notices.push(`${name} back after ${Math.round(awayMs / MINUTE)}`);
    });
  };

  const pair = (name: string) =>
    phones.pair({
      code: phones.codes.create().code,
      agentId: name,
      name,
      model: "",
    }).id;

  const connect = (id: string) => {
    commands.connect(phones.require(id), socket);
    phones.touch(phones.require(id));
  };

  const disconnect = (id: string) => {
    commands.disconnect(id, socket);
    phones.touch(phones.require(id));
  };

  beforeEach(() => {
    jest.useFakeTimers();
    database = openDatabase(":memory:");
    notices = [];
    start();
  });

  afterEach(() => {
    phones.stop();
    database.close();
    jest.useRealTimers();
  });

  test("is reported once after ten minutes, and once when it is back", () => {
    const id = pair("moto");
    connect(id);
    jest.advanceTimersByTime(60 * MINUTE);

    disconnect(id);
    jest.advanceTimersByTime(9 * MINUTE);
    connect(id);
    jest.advanceTimersByTime(60 * MINUTE);
    expect(notices).toEqual([]);

    disconnect(id);
    jest.advanceTimersByTime(90 * MINUTE);
    expect(notices).toEqual(["moto lost for 10"]);

    connect(id);
    jest.advanceTimersByTime(60 * MINUTE);
    expect(notices).toEqual(["moto lost for 10", "moto back after 90"]);

    disconnect(id);
    jest.advanceTimersByTime(11 * MINUTE);
    expect(notices).toHaveLength(3);
  });

  test("is not reported when it was unbound, nor as back when bound again", () => {
    const unbound = pair("old");
    const id = pair("moto");
    phones.remove(unbound);
    jest.advanceTimersByTime(11 * MINUTE);
    expect(notices).toEqual(["moto lost for 10"]);

    connect(pair("moto"));
    jest.advanceTimersByTime(MINUTE);
    expect(phones.require(id).lostSince).toBeNull();
    expect(notices).toHaveLength(1);
  });

  test("is not reported again after a restart, nor blamed for the downtime", () => {
    const gone = pair("gone");
    const fine = pair("fine");
    connect(fine);
    jest.advanceTimersByTime(11 * MINUTE);
    expect(notices).toEqual(["gone lost for 10"]);

    phones.stop();
    jest.advanceTimersByTime(49 * MINUTE);
    start();
    jest.advanceTimersByTime(6 * MINUTE);
    connect(fine);
    jest.advanceTimersByTime(24 * MINUTE);
    expect(notices).toHaveLength(1);

    phones.heartbeat(phones.require(gone), {});
    jest.advanceTimersByTime(MINUTE);
    expect(notices.slice(1)).toEqual(["gone back after 90"]);
  });
});

test("the chat hears that a phone is gone, and quietly that it is back", async () => {
  const app = await startHarness({
    presence: { checkMs: 10, onlineMs: 50, lostMs: 100 },
  });
  const phone = await app.phone();
  const notice = (start: string) =>
    eventually(() =>
      app.telegram.messages.find(({ text }) => text.startsWith(start)),
    );

  phone.disconnect();
  const lost = await notice("⚠️ 测试手机 掉线了\nSIM 1 T-Mobile、SIM 2 卡二\n");
  expect(lost.disable_notification).toBeUndefined();

  await phone.connect();
  const back = await notice("✅ 测试手机 又连上了\n");
  expect(back.disable_notification).toBe(true);
  await app.stop();
});

test("says how long it was away and how much battery it had", () => {
  const phone: Phone = {
    id: "p1",
    name: "moto",
    model: "",
    online: false,
    lastSeenAt: 0,
    pairedAt: 0,
    battery: { percent: 3, charging: false },
    sims: [],
  };

  expect(lostText(phone, 10 * MINUTE)).toBe(
    "⚠️ moto 掉线了\n已经 10 分钟没连上，收不到来电提醒，也打不了电话。新短信等它连上后补发。\n掉线前电量 3%",
  );
  expect(lostText({ ...phone, battery: null }, 10 * MINUTE)).toEndWith(
    "补发。",
  );
  expect(backText(phone, 60 * MINUTE)).toEndWith("这次掉线 1 小时");
  expect(backText(phone, 135 * MINUTE)).toEndWith("这次掉线 2 小时 15 分钟");
});

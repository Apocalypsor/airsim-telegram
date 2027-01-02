import { afterEach, beforeEach, expect, jest, test } from "bun:test";
import { existsSync, mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { TelegramClient, tl } from "@mtcute/bun";
import { CallerName } from "@server/caller/name";

const ALICE = { firstName: "Alice", lastName: "· SIM 1" };
const BOB = { firstName: "Bob", lastName: "· SIM 2" };

let directory: string;
let file: string;
/** What Telegram shows, and every name it was given. */
let profile: string;
let names: string[];
let offline: boolean;

const telegram = {
  call: async (request: tl.RpcMethod) => {
    if (offline) await new Promise(() => {});
    if (request._ === "users.getUsers")
      return [{ _: "user", firstName: profile }];
    if (request._ !== "account.updateProfile") throw new Error(request._);
    profile = request.firstName ?? "";
    names.push(profile);
  },
} as unknown as Pick<TelegramClient, "call">;

const settle = async () => {
  for (let turn = 0; turn < 20; turn++) await Promise.resolve();
};
const wait = async (milliseconds: number) => {
  jest.advanceTimersByTime(milliseconds);
  await settle();
};

beforeEach(() => {
  jest.useFakeTimers();
  directory = mkdtempSync(join(tmpdir(), "telesim-"));
  file = join(directory, "name.json");
  profile = "TeleSIM";
  names = [];
  offline = false;
});

afterEach(() => {
  jest.useRealTimers();
  rmSync(directory, { recursive: true });
});

test("gives the account its own name back after the call", async () => {
  const name = new CallerName(telegram, file);
  await name.show(ALICE);
  expect(profile).toBe("Alice");
  expect(existsSync(file)).toBe(true);

  name.restore();
  await wait(5_000);
  expect(names).toEqual(["Alice", "TeleSIM"]);
  expect(existsSync(file)).toBe(false);
});

test("respects a name the owner has chosen since the last call", async () => {
  const name = new CallerName(telegram, file);
  await name.show(ALICE);
  name.restore();
  await wait(5_000);

  profile = "Dov Phone";
  await name.show(BOB);
  name.restore();
  await wait(5_000);
  expect(names).toEqual(["Alice", "TeleSIM", "Bob", "Dov Phone"]);
});

test("does not take the name of a caller for its own", async () => {
  const name = new CallerName(telegram, file);
  await name.show(ALICE);
  name.restore();
  await wait(1_000);
  await name.show(BOB);
  name.restore();
  await wait(5_000);
  expect(names).toEqual(["Alice", "Bob", "TeleSIM"]);
});

test("the next start restores a name that a crash left behind", async () => {
  await new CallerName(telegram, file).show(ALICE);
  new CallerName(telegram, file);
  await wait(1);
  expect(names).toEqual(["Alice", "TeleSIM"]);
  expect(existsSync(file)).toBe(false);
});

test("rings in time even when Telegram is slow to change the name", async () => {
  offline = true;
  let ringing = false;
  void new CallerName(telegram, file).show(ALICE).then(() => {
    ringing = true;
  });
  await wait(1_499);
  expect(ringing).toBe(false);
  await wait(1);
  expect(ringing).toBe(true);
});

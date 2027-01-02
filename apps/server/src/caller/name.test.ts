import { afterEach, beforeEach, expect, jest, test } from "bun:test";
import { existsSync, mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { TelegramClient } from "@mtcute/bun";
import { CallerName } from "@server/caller/name";

const OWN = { firstName: "TeleSIM", lastName: "" };
const ALICE = { firstName: "Alice", lastName: "· SIM 1" };
const BOB = { firstName: "Bob", lastName: "· SIM 2" };

let directory: string;
let file: string;
let names: string[];
/** Answers to the changes, in order; each waits until it is called. */
let answers: (() => void)[];

const telegram = {
  call: ({ firstName }: { firstName: string }) => {
    names.push(firstName);
    return new Promise<void>((resolve) => answers.push(resolve));
  },
} as unknown as Pick<TelegramClient, "call">;

const settle = async () => {
  for (const answer of answers.splice(0)) answer();
  for (let turn = 0; turn < 5; turn++) await Promise.resolve();
};

beforeEach(() => {
  jest.useFakeTimers();
  directory = mkdtempSync(join(tmpdir(), "telesim-"));
  file = join(directory, "name.json");
  names = [];
  answers = [];
});

afterEach(() => {
  jest.useRealTimers();
  rmSync(directory, { recursive: true });
});

test("gives the account its own name back after the call", async () => {
  const name = new CallerName(telegram, file, OWN);
  const shown = name.show(ALICE);
  await settle();
  await shown;
  expect(existsSync(file)).toBe(true);

  name.restore();
  jest.advanceTimersByTime(5_000);
  await settle();
  expect(names).toEqual(["Alice", "TeleSIM"]);
  expect(existsSync(file)).toBe(false);
});

test("the next start restores a name that a crash left behind", async () => {
  void new CallerName(telegram, file, OWN).show(ALICE);
  await settle();

  // By now Telegram says that the account is called Alice.
  new CallerName(telegram, file, ALICE);
  jest.advanceTimersByTime(1);
  await settle();
  expect(names).toEqual(["Alice", "TeleSIM"]);
  expect(existsSync(file)).toBe(false);
});

test("a call during the change back keeps the own name safe", async () => {
  const name = new CallerName(telegram, file, OWN);
  void name.show(ALICE);
  await settle();
  name.restore();
  jest.advanceTimersByTime(5_000);
  void name.show(BOB);
  await settle();
  expect(names).toEqual(["Alice", "TeleSIM", "Bob"]);
  expect(existsSync(file)).toBe(true);
});

test("rings in time even when Telegram is slow to change the name", async () => {
  const name = new CallerName(telegram, file, OWN);
  let ringing = false;
  void name.show(ALICE).then(() => {
    ringing = true;
  });
  jest.advanceTimersByTime(1_500);
  for (let turn = 0; turn < 5; turn++) await Promise.resolve();
  expect(ringing).toBe(true);
});

import { expect, test } from "bun:test";
import { fileURLToPath } from "node:url";

const FIXTURE = fileURLToPath(
  new URL("../testing/telegram-calls.ts", import.meta.url),
);

/** The real library on both ends; only Telegram in between is replaced. */
const play = async (...scenarios: string[]) => {
  const child = Bun.spawn([process.execPath, FIXTURE, ...scenarios], {
    stderr: "ignore",
  });
  const output = await new Response(child.stdout).text();
  return output
    .split("\n")
    .filter((line) => line.startsWith('{"scenario"'))
    .map((line) => JSON.parse(line));
};

test("carries sound both ways until one side hangs up", async () => {
  const sound = { frame: 320, heardAtPhone: [440], heardAtServer: [1000] };
  expect(await play("talk", "remote")).toEqual([
    {
      scenario: "talk",
      seen: ["ringing", "accepted", "finished"],
      discarded: ["Hangup"],
      listeners: 0,
      ...sound,
    },
    {
      scenario: "remote",
      seen: ["ringing", "accepted", "finished"],
      discarded: [],
      listeners: 0,
      ...sound,
    },
  ]);
}, 20_000);

test("tells declining, being busy and not reacting apart", async () => {
  const silence = {
    listeners: 0,
    frame: 0,
    heardAtPhone: [],
    heardAtServer: [],
  };
  expect(
    await play("declined", "busy", "waiting", "refused", "cancelled"),
  ).toEqual([
    {
      scenario: "declined",
      seen: ["ringing", "declined"],
      discarded: [],
      ...silence,
    },
    { scenario: "busy", seen: ["busy"], discarded: [], ...silence },
    {
      scenario: "waiting",
      seen: ["ringing", "finished"],
      discarded: ["Missed"],
      ...silence,
    },
    {
      scenario: "refused",
      seen: ["lost", "refused"],
      discarded: [],
      ...silence,
    },
    {
      scenario: "cancelled",
      seen: ["finished"],
      discarded: ["Missed"],
      ...silence,
    },
  ]);
}, 20_000);

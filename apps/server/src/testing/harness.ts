import { spyOn } from "bun:test";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { type CallTiming, defaultTiming } from "@server/calls/service";
import type { defaultLiveness } from "@server/http/sockets";
import type { defaultPresence } from "@server/phones/service";
import { startServer } from "@server/server";
import { FakePage } from "@server/testing/page";
import { FakePhone } from "@server/testing/phone";
import { signInitData, startFakeTelegram } from "@server/testing/telegram";

// Structured logs would bury the test report.
spyOn(console, "info").mockImplementation(() => {});

export const OWNER = 1001;
export const BOT_TOKEN = "42:test";

/** Production rules, compressed so that a test can wait for them. */
export const fastTiming: CallTiming = {
  ...defaultTiming,
  clientGraceMs: 300,
  agentGraceMs: 400,
  dialLifetimeMs: 250,
  answerRetryMs: 20,
  answerDeadlineMs: 250,
  hangupRetryMs: 20,
  hangupLifetimeMs: 400,
  hangupAttempts: 3,
  hangupSlowRetryMs: 20,
};

export type Harness = Awaited<ReturnType<typeof startHarness>>;

/**
 * The whole server on a real port, with only Telegram replaced. Its timers race
 * with real sockets, which fake timers cannot drive, so the tests use the clock.
 */
export const startHarness = async (
  options: {
    dataDirectory?: string;
    timing?: CallTiming;
    liveness?: typeof defaultLiveness;
    presence?: typeof defaultPresence;
    botToken?: string;
  } = {},
) => {
  const botToken = options.botToken ?? BOT_TOKEN;
  const telegram = startFakeTelegram(OWNER);
  const server = startServer(
    {
      botToken,
      ownerId: OWNER,
      publicUrl: "https://sim.example.com",
      telegramApiUrl: telegram.url,
      port: 0,
      dataDirectory: options.dataDirectory ?? ":memory:",
      pageDirectory: "/nonexistent",
    },
    options.timing ?? fastTiming,
    options.liveness,
    options.presence,
  );
  void server.bot.start();
  const origin = `http://127.0.0.1:${server.port}`;

  const page = (userId = OWNER) =>
    new FakePage(origin, signInitData(userId, botToken));

  return {
    origin,
    telegram,
    page,
    /** A bound phone that is online and has reported its SIM cards. */
    async phone() {
      const { body } = await page().request<{ code: string }>(
        "POST",
        "/pairings",
      );
      const phone = new FakePhone(origin);
      await phone.pair(body.code);
      await phone.heartbeat();
      await phone.connect();
      return phone;
    },
    async stop() {
      await server.stop();
      telegram.stop();
    },
  };
};

/** Runs with a data directory that outlives a restart of the server. */
export const withDirectory = async (
  run: (directory: string) => Promise<void>,
) => {
  const directory = mkdtempSync(join(tmpdir(), "telesim-"));
  try {
    await run(directory);
  } finally {
    rmSync(directory, { recursive: true });
  }
};

/** Polls until the check returns something truthy. */
export const eventually = async <T>(
  check: () => T | Promise<T>,
  timeoutMs = 2_000,
): Promise<NonNullable<T>> => {
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    const value = await check();
    if (value) return value;
    if (Date.now() > deadline)
      throw new Error(`timed out waiting for ${check.toString()}`);
    await Bun.sleep(5);
  }
};

/** One 20 ms frame filled with a recognisable sample value. */
export const frameOf = (value: number) =>
  new Uint8Array(new Int16Array(160).fill(value).buffer);

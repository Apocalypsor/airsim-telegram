import { expect, test } from "bun:test";
import { startServer } from "@server/server";
import { persist } from "@server/telegram/persist";
import { eventually } from "@server/testing/harness";
import { startFakeTelegram } from "@server/testing/telegram";
import { HttpError, type Transformer } from "grammy";

const never = new AbortController().signal;
const failure = (error_code: number) => ({
  ok: false as const,
  error_code,
  description: "no",
  parameters: { retry_after: 0 },
});

/** Calls the API through `persist`; each outcome answers one attempt. */
const request = async (
  method: "sendMessage" | "getUpdates",
  outcomes: (number | HttpError | "ok")[],
  stopped = never,
) => {
  let attempts = 0;
  const call = (async () => {
    const outcome = outcomes[Math.min(attempts++, outcomes.length - 1)];
    if (outcome instanceof HttpError) throw outcome;
    return typeof outcome === "number"
      ? failure(outcome)
      : { ok: true, result: true };
  }) as unknown as Parameters<Transformer>[0];

  const response = await persist(stopped)(call, method, {} as never).catch(
    (error) => error,
  );
  return { response, attempts };
};

test("repeats what Telegram may accept later", async () => {
  const { response, attempts } = await request("sendMessage", [500, 429, "ok"]);
  expect(response).toMatchObject({ ok: true });
  expect(attempts).toBe(3);
});

test("gives up on what Telegram will never accept", async () => {
  expect((await request("sendMessage", [400])).attempts).toBe(1);
  expect((await request("sendMessage", [500])).attempts).toBe(20);
});

test("being stopped while still connecting is not a failure", async () => {
  const telegram = startFakeTelegram(1);
  telegram.broken.add("deleteWebhook");
  const server = startServer({
    botToken: "42:test",
    ownerId: 1,
    publicUrl: "https://sim.example.com",
    telegramApiUrl: telegram.url,
    port: 0,
    dataDirectory: ":memory:",
    pageDirectory: "/nonexistent",
    caller: null,
  });
  const running = server.bot.start();
  await eventually(() => telegram.calls.includes("setMyCommands"));
  await server.stop();
  await running;
  telegram.stop();
});

test("leaves polling to grammY and stops with the server", async () => {
  const offline = new HttpError("offline", null);
  expect((await request("getUpdates", [500])).attempts).toBe(1);
  const stopped = AbortSignal.abort();
  const { response, attempts } = await request(
    "sendMessage",
    [offline],
    stopped,
  );
  expect(response).toBe(offline);
  expect(attempts).toBe(1);
});

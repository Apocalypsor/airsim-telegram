import { resolve } from "node:path";
import { CallService, type CallTiming } from "@server/calls/service";
import type { Config } from "@server/config";
import { openDatabase } from "@server/db/client";
import { Events } from "@server/events";
import { agentRoutes } from "@server/http/agent";
import { appRoutes } from "@server/http/app";
import { pageHandler } from "@server/http/page";
import { createSockets, type defaultLiveness } from "@server/http/sockets";
import { MessageService } from "@server/messages/service";
import { CommandQueue } from "@server/phones/commands";
import { type defaultPresence, PhoneService } from "@server/phones/service";
import { TelegramBot } from "@server/telegram/bot";
import { verifyInitData } from "@server/telegram/init-data";
import { Elysia } from "elysia";

const MAX_BODY_BYTES = 64 * 1024;

/** Wires everything together and starts listening. */
export const startServer = (
  config: Config,
  timing?: CallTiming,
  liveness?: typeof defaultLiveness,
  presence?: typeof defaultPresence,
) => {
  const database = openDatabase(
    config.dataDirectory === ":memory:"
      ? ":memory:"
      : resolve(config.dataDirectory, "telesim.sqlite"),
  );
  const events = new Events();
  const commands = new CommandQueue();
  const phones = new PhoneService(database.orm, commands, events, presence);
  const messages = new MessageService(database.orm, phones, commands, events);
  const calls = new CallService(
    database.orm,
    phones,
    commands,
    events,
    config.publicUrl,
    timing,
  );
  const bot = new TelegramBot({ config, events, phones, messages, calls });
  const authorize = (initData: string) =>
    verifyInitData(initData, config.botToken) === config.ownerId;
  const botUsername = () => bot.username;

  const http = new Elysia()
    .get("/healthz", () => ({ ok: true }))
    .use(agentRoutes({ phones, messages, calls, commands, botUsername }))
    .use(
      appRoutes({
        phones,
        messages,
        calls,
        publicUrl: config.publicUrl,
        botUsername,
        authorize,
      }),
    );
  const sockets = createSockets(
    { events, phones, calls, commands, authorize },
    liveness,
  );
  const page = pageHandler(config.pageDirectory);

  const server = Bun.serve({
    port: config.port,
    hostname: "0.0.0.0",
    maxRequestBodySize: MAX_BODY_BYTES,
    websocket: sockets.handler,
    async fetch(request, server) {
      const url = new URL(request.url);
      const upgraded = sockets.upgrade(request, url, server);
      if (upgraded !== null) return upgraded;

      const file = request.method === "GET" ? await page(url.pathname) : null;
      return file ?? http.handle(request);
    },
  });

  messages.resume();
  calls.resume();

  return {
    port: server.port,
    bot,
    async stop() {
      // Closing the sockets would otherwise start hanging up live calls.
      calls.stop();
      sockets.stop();
      commands.stop();
      phones.stop();
      await Promise.allSettled([bot.stop(), server.stop(true)]);
      database.close();
    },
  };
};

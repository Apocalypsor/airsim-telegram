import { loadConfig } from "@server/config";
import { startServer } from "@server/server";
import { log } from "@server/utils/log";

const config = (() => {
  try {
    return loadConfig(process.env);
  } catch (error) {
    console.error(error instanceof Error ? error.message : error);
    process.exit(1);
  }
})();

const server = startServer(config);
log("server_started", { port: server.port });

const shutdown = async () => {
  await server.stop();
  process.exit(0);
};
process.on("SIGTERM", shutdown);
process.on("SIGINT", shutdown);

// Without the bot nobody learns about calls, so let the container restart.
server.bot.start().catch(() => {
  console.error("Telegram 连接中断，请检查 TELEGRAM_BOT_TOKEN 和网络");
  process.exit(1);
});

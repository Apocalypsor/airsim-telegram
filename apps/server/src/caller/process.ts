import { fileURLToPath } from "node:url";
import type { CallerReport, StartCaller } from "@server/caller/protocol";
import type { Config } from "@server/config";

const MAIN = fileURLToPath(new URL("./main.ts", import.meta.url));
/** Enough to hang up a call that is going on. */
const STOP_MS = 2_000;

/**
 * Runs the second account as a process of its own: the library for the sound
 * of Telegram calls is native code, and a crash must not take the SMS and the
 * hang-ups down with it.
 */
export const callerProcess =
  (
    { ownerId, dataDirectory }: Config,
    { apiId, apiHash }: NonNullable<Config["caller"]>,
  ): StartCaller =>
  (report) => {
    let connected = true;
    const child = Bun.spawn([process.execPath, MAIN], {
      // Nothing else, in particular not the token of the bot.
      env: {
        TELEGRAM_API_ID: apiId,
        TELEGRAM_API_HASH: apiHash,
        TELEGRAM_OWNER_ID: String(ownerId),
        DATA_DIR: dataDirectory,
      },
      stdio: ["ignore", "inherit", "inherit"],
      serialization: "advanced",
      ipc: (message) => report(message as CallerReport),
      onExit: () => {
        connected = false;
        report({ type: "exit" });
      },
    });

    return {
      send: (command) => {
        if (connected) child.send(command);
      },
      async stop() {
        if (!connected) return;
        connected = false;
        child.disconnect();
        await Promise.race([child.exited, Bun.sleep(STOP_MS)]);
        child.kill("SIGKILL");
      },
    };
  };

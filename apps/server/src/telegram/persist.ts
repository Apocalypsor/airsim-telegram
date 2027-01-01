import { setTimeout as sleep } from "node:timers/promises";
import { HttpError, type Transformer } from "grammy";

const PAUSE_SECONDS = 3;
const MAX_PAUSE_SECONDS = 60;
/** About a minute; a request Telegram keeps failing on is not worth more. */
const MAX_SERVER_ERRORS = 20;

/**
 * Keeps trying while Telegram cannot be reached, at a steady pace, so that
 * everything goes out as soon as it is back. Long polling is left alone: grammY
 * already repeats that itself.
 */
export const persist =
  (stopped: AbortSignal): Transformer =>
  async (call, method, payload, signal) => {
    if (method === "getUpdates") return call(method, payload, signal);

    for (let failures = 1; ; failures++) {
      const response = await call(method, payload, signal).catch((error) => {
        if (stopped.aborted || !(error instanceof HttpError)) throw error;
        return null;
      });

      if (response?.ok) return response;
      if (response) {
        const limited = response.error_code === 429;
        const broken = response.error_code >= 500;
        if (!limited && !(broken && failures < MAX_SERVER_ERRORS))
          return response;
      }

      const pause = response?.parameters?.retry_after ?? PAUSE_SECONDS;
      await sleep(Math.min(pause, MAX_PAUSE_SECONDS) * 1000, undefined, {
        signal: stopped,
      });
    }
  };

import { mkdirSync } from "node:fs";
import { resolve } from "node:path";
import { MtPeerNotFoundError, TelegramClient, tl } from "@mtcute/bun";
import type { Trouble } from "@server/caller/protocol";

/** The second Telegram account. Bots cannot call, so an ordinary one has to. */
export const openAccount = (env: Record<string, string | undefined>) => {
  const apiId = Number(env.TELEGRAM_API_ID?.trim());
  const apiHash = env.TELEGRAM_API_HASH?.trim() ?? "";
  const ownerId = Number(env.TELEGRAM_OWNER_ID?.trim());

  if (!Number.isSafeInteger(apiId) || apiId <= 0)
    throw new Error("TELEGRAM_API_ID 没有填，或者不是数字");
  if (!/^[0-9a-f]{32}$/i.test(apiHash))
    throw new Error("TELEGRAM_API_HASH 没有填，或者不是 32 位的字母和数字");
  if (!Number.isSafeInteger(ownerId) || ownerId <= 0)
    throw new Error("TELEGRAM_OWNER_ID 没有填，或者不是数字");

  // Whoever has the session file is logged in as this account.
  process.umask(0o077);
  const directory = resolve(env.DATA_DIR || "data");
  mkdirSync(directory, { recursive: true });

  const telegram = new TelegramClient({
    apiId,
    apiHash,
    storage: resolve(directory, "caller.session"),
    updates: { catchUp: false },
    logLevel: 1,
  });
  return { telegram, ownerId, directory };
};

/** Null for errors that may pass by themselves. */
export const troubleOf = (error: unknown): Trouble | null => {
  if (!tl.RpcError.is(error)) return null;
  // Logged out in the settings of the account, or banned.
  if (error.code === tl.RpcError.UNAUTHORIZED) return "login";
  return error.text === "USER_PRIVACY_RESTRICTED" ? "privacy" : null;
};

/**
 * The owner as Telegram wants to see it in requests, or null while the account
 * has not met them: a user ID alone is not enough to call somebody.
 */
export const findOwner = async (telegram: TelegramClient, ownerId: number) => {
  // Reading the chats makes the client remember everybody in them.
  for await (const _ of telegram.iterDialogs({ limit: 50 }));
  try {
    return await telegram.resolveUser(ownerId);
  } catch (error) {
    if (error instanceof MtPeerNotFoundError) return null;
    throw error;
  }
};

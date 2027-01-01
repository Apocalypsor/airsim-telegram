import { createHmac, timingSafeEqual } from "node:crypto";

const MAX_AGE_SECONDS = 24 * 60 * 60;
/** Tolerated clock difference between Telegram and this server. */
const MAX_SKEW_SECONDS = 5 * 60;

/** The Telegram user that opened the Mini App, or null when forged or stale. */
export const verifyInitData = (
  initData: string,
  botToken: string,
  now = Date.now(),
): number | null => {
  const fields = new URLSearchParams(initData);
  const hash = Buffer.from(fields.get("hash") ?? "", "hex");
  fields.delete("hash");

  const checkString = [...fields]
    .map(([name, value]) => `${name}=${value}`)
    .sort()
    .join("\n");
  const key = createHmac("sha256", "WebAppData").update(botToken).digest();
  const expected = createHmac("sha256", key).update(checkString).digest();

  if (hash.length !== expected.length || !timingSafeEqual(hash, expected))
    return null;

  const age = now / 1000 - Number(fields.get("auth_date"));
  if (!(age > -MAX_SKEW_SECONDS && age < MAX_AGE_SECONDS)) return null;

  try {
    const { id } = JSON.parse(fields.get("user") ?? "");
    return typeof id === "number" ? id : null;
  } catch {
    return null;
  }
};

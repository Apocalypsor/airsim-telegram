export interface Config {
  botToken: string;
  ownerId: number;
  /** Public HTTPS origin without a trailing slash. */
  publicUrl: string;
  telegramApiUrl: string;
  port: number;
  dataDirectory: string;
  pageDirectory: string;
  /** For the second account that calls the owner; null without one. */
  caller: { apiId: string; apiHash: string } | null;
}

export const loadConfig = (env: Record<string, string | undefined>): Config => {
  const problems: string[] = [];

  const required = (name: string) => {
    const value = env[name]?.trim();
    if (!value) problems.push(`缺少 ${name}`);
    return value ?? "";
  };

  const botToken = required("TELEGRAM_BOT_TOKEN");
  const ownerId = Number(required("TELEGRAM_OWNER_ID"));
  const publicUrl = required("PUBLIC_URL").replace(/\/+$/, "");

  if (env.TELEGRAM_OWNER_ID && !Number.isSafeInteger(ownerId))
    problems.push("TELEGRAM_OWNER_ID 必须是数字");

  if (publicUrl && !isHttpsOrigin(publicUrl))
    problems.push("PUBLIC_URL 必须是 https:// 开头的域名，不带路径");

  const apiId = env.TELEGRAM_API_ID?.trim();
  const apiHash = env.TELEGRAM_API_HASH?.trim();
  if (Boolean(apiId) !== Boolean(apiHash))
    problems.push("TELEGRAM_API_ID 和 TELEGRAM_API_HASH 要么都填，要么都不填");

  if (problems.length > 0) throw new Error(problems.join("\n"));

  return {
    botToken,
    ownerId,
    publicUrl,
    telegramApiUrl:
      env.TELEGRAM_API_URL?.replace(/\/+$/, "") || "https://api.telegram.org",
    port: Number(env.PORT || 8787),
    dataDirectory: env.DATA_DIR || "data",
    pageDirectory: env.PAGE_DIR || "apps/page/dist",
    caller: apiId && apiHash ? { apiId, apiHash } : null,
  };
};

const isHttpsOrigin = (value: string) => {
  try {
    const url = new URL(value);
    return url.protocol === "https:" && url.origin === value;
  } catch {
    return false;
  }
};

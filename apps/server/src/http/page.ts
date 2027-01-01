import { resolve } from "node:path";

const HEADERS = {
  "content-security-policy": [
    "default-src 'self'",
    "script-src 'self' https://telegram.org",
    "style-src 'self' 'unsafe-inline'",
    "img-src 'self' data:",
    "media-src 'self' blob: data:",
    "connect-src 'self'",
    // Telegram's web clients show Mini Apps in a frame.
    "frame-ancestors 'self' https://web.telegram.org https://*.web.telegram.org",
    "base-uri 'none'",
    "form-action 'none'",
  ].join("; "),
  "referrer-policy": "no-referrer",
  "x-content-type-options": "nosniff",
  "permissions-policy": "microphone=(self), camera=(), geolocation=()",
};

/** Serves the built Mini App. */
export const pageHandler = (directory: string) => {
  const root = resolve(directory);

  return async (pathname: string) => {
    const name =
      pathname === "/"
        ? "index.html"
        : pathname === "/pair"
          ? "pair.html"
          : pathname.slice(1);
    const path = resolve(root, name);
    if (!path.startsWith(`${root}/`)) return null;

    const file = Bun.file(path);
    if (!(await file.exists())) return null;

    return new Response(file, {
      headers: {
        ...HEADERS,
        // Asset names contain a content hash; pages must always be fresh.
        "cache-control": pathname.startsWith("/assets/")
          ? "public, max-age=31536000, immutable"
          : "no-cache",
      },
    });
  };
};

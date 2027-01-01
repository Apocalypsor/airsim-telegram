import { defaultStringifySearch } from "@tanstack/react-router";

/**
 * Where a link from the chat leads. The bot can only open the root address, so
 * it passes the destination as a query string.
 */
export const launchPath = (query: string): string | null => {
  const params = new URLSearchParams(query);
  const call = params.get("call");
  const phone = params.get("phone") ?? undefined;
  const peer = params.get("peer");
  const dial = params.get("dial");

  if (call) return `/call/${encodeURIComponent(call)}`;
  if (phone && peer !== null)
    return `/chat${defaultStringifySearch({ phone, peer })}`;
  if (dial !== null)
    return `/calls${defaultStringifySearch({ view: "dial", phone, number: dial })}`;
  if (params.get("tab") === "messages") return "/messages";

  return null;
};

/** The dial pad with everything filled in, ready for a tap on 拨号. */
export const dialPadPath = ({
  phoneId,
  sim,
  number,
}: {
  phoneId: string;
  sim: string;
  number: string;
}) =>
  `/calls${defaultStringifySearch({ view: "dial", phone: phoneId, sim, number })}`;

/**
 * Moves the destination into the router's part of the address. The query is
 * removed, so a reload stays where the user is instead of starting over.
 */
export const consumeLaunch = () => {
  const path = launchPath(window.location.search);
  // Telegram's own parameters arrive in the hash; its script has read them.
  const launched = window.location.hash.includes("tgWebApp");
  if (!path && !launched) return;

  window.history.replaceState(
    null,
    "",
    `${window.location.pathname}#${path ?? "/"}`,
  );
};

/** Strips formatting. Returns an empty string when the text is not dialable. */
export const normalizeNumber = (value: string) => {
  const compact = value.trim().replace(/[\s().-]/g, "");

  return /^\+?[0-9*#]{1,40}$/.test(compact) ? compact : "";
};

/**
 * `+1 212 555 0100` and `2125550100` are the same person. Comparing the last
 * ten digits avoids guessing the country; shorter numbers must match exactly.
 */
export const sameNumber = (left: string, right: string) => {
  if (left === right) return true;
  // Both say which country they belong to, so these are two different people.
  if (left.startsWith("+") && right.startsWith("+")) return false;

  const [a, b] = [left, right].map((value) => value.replace(/\D/g, ""));
  if (!a || !b || a.length < 10 || b.length < 10) return false;

  return a.slice(-10) === b.slice(-10);
};

/**
 * How a conversation with this number or sender is filed: under a name that is
 * already known when it only differs in the prefix.
 */
export const matchPeer = (value: string, known: string[]) => {
  const peer = normalizeNumber(value) || value.trim();
  if (known.includes(peer)) return peer;

  const [similar, ...others] = known.filter((other) => sameNumber(other, peer));
  // With two candidates there is no telling whom the short form means.
  return similar !== undefined && others.length === 0 ? similar : peer;
};

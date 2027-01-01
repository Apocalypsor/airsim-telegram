const FIRST_MS = 500;
const LONGEST_MS = 15_000;

/**
 * How long to wait before trying again. Half of it is random, so that pages
 * do not all return at the same moment after a server restart.
 */
export const backoff = (attempt: number, random = Math.random) => {
  const limit = Math.min(LONGEST_MS, FIRST_MS * 2 ** attempt);
  return limit / 2 + (random() * limit) / 2;
};

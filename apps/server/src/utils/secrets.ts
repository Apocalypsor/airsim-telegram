import { createHash, randomBytes, timingSafeEqual } from "node:crypto";

export const randomToken = () => randomBytes(32).toString("base64url");

export const hashSecret = (value: string) =>
  createHash("sha256").update(value).digest("hex");

/** Compares a supplied secret with a stored SHA-256 hash in constant time. */
export const secretMatches = (supplied: string, storedHash: string) => {
  const actual = Buffer.from(hashSecret(supplied));
  const expected = Buffer.from(storedHash);

  return actual.length === expected.length && timingSafeEqual(actual, expected);
};

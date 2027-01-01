import { randomInt } from "node:crypto";
import { AppError } from "@server/utils/errors";

const LIFETIME_MS = 10 * 60_000;
const MAX_FAILURES = 20;

/**
 * One-time codes, kept in memory: a restart only means asking for a new one.
 * Failures are counted globally because eight digits must not be guessable by
 * spreading attempts over many addresses.
 */
export class PairingCodes {
  private readonly codes = new Map<string, number>();
  private failures: number[] = [];

  constructor(private readonly now: () => number = Date.now) {}

  create() {
    this.prune();
    const code = String(randomInt(100_000_000)).padStart(8, "0");
    const expiresAt = this.now() + LIFETIME_MS;
    this.codes.set(code, expiresAt);
    return { code, expiresAt };
  }

  /** Uses up the code, or throws. */
  redeem(code: string) {
    this.prune();

    if (this.failures.length >= MAX_FAILURES)
      throw new AppError(429, "too_many_attempts", "尝试次数过多，请稍后再试");

    if (!this.codes.delete(code)) {
      this.failures.push(this.now());
      throw new AppError(404, "invalid_code", "配对码不对或已过期");
    }
  }

  private prune() {
    const now = this.now();

    for (const [code, expiresAt] of this.codes)
      if (expiresAt <= now) this.codes.delete(code);

    this.failures = this.failures.filter((at) => now - at < LIFETIME_MS);
  }
}

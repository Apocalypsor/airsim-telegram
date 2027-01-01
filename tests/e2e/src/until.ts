/** Repeats the check until it returns something, and says what was missing. */
export const until = async <T>(
  what: string,
  check: () => T | Promise<T>,
  timeoutMs = 30_000,
): Promise<NonNullable<T>> => {
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    const value = await check();
    if (value) return value;
    if (Date.now() > deadline) throw new Error(`等不到：${what}`);
    await Bun.sleep(200);
  }
};

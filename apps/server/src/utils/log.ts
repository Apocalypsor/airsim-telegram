type Fields = Record<string, string | number | boolean | null | undefined>;

/**
 * One JSON object per line. Never pass phone numbers, names, message bodies,
 * secrets or raw errors from HTTP clients, whose text can contain a token.
 */
export const log = (event: string, fields: Fields = {}) =>
  console.info(
    JSON.stringify({ at: new Date().toISOString(), event, ...fields }),
  );

/** Enough of an ID to correlate log lines. */
export const tag = (id: string) => id.slice(0, 8);

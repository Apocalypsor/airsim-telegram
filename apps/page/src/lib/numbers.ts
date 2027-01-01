export interface TextPart {
  /** Position in the whole text. */
  start: number;
  text: string;
  /** Set when the text is a phone number. */
  number: string | null;
}

/** Strips formatting. Returns an empty string when it cannot be dialled. */
export const normalizeNumber = (value: string) => {
  const compact = value.trim().replace(/[\s().-]/g, "");
  return /^\+?[0-9*#]{1,40}$/.test(compact) ? compact : "";
};

/** What is left of pasted text when only dialable characters are kept. */
export const dialableCharacters = (value: string) =>
  value.replace(/[^0-9+*#]/g, "");

/** Anything that could be one, except when it starts like `2027-01-01`. */
const CANDIDATE = /(?!\d{4}-\d{1,2}-\d)\+?\d[\d ()-]{7,17}\d/g;

/**
 * Finds phone numbers in an SMS. Codes, dates and amounts are shorter than ten
 * digits, so only longer runs or ones with a country code count.
 */
export const splitNumbers = (body: string): TextPart[] => {
  const parts: TextPart[] = [];
  let end = 0;

  for (const match of body.matchAll(CANDIDATE)) {
    const number = normalizeNumber(match[0]);
    const digits = number.replace(/\D/g, "").length;
    const touchesText =
      /[\w/]/.test(body[match.index - 1] ?? "") ||
      /[\w/]/.test(body[match.index + match[0].length] ?? "");
    if (!number || digits < 10 || digits > 13 || touchesText) continue;

    if (match.index > end)
      parts.push({
        start: end,
        text: body.slice(end, match.index),
        number: null,
      });
    parts.push({ start: match.index, text: match[0], number });
    end = match.index + match[0].length;
  }

  if (end < body.length)
    parts.push({ start: end, text: body.slice(end), number: null });
  return parts;
};

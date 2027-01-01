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
 * A number that is already complete before a space: in one piece, or spaced the
 * Chinese or the American way. What follows, as in `13800138000 2号楼`, belongs
 * to the text. Other spacings are left alone, because they are ambiguous.
 */
const COMPLETE =
  /^(?:\+?[\d()-]{10,}|(?:\+?86[ -]?)?1\d\d \d{4} \d{4}|(?:\+?1[ -]?)?\(?\d{3}\)? ?\d{3}[ -]\d{4})(?= )/;

const countDigits = (text: string) => text.replace(/\D/g, "").length;

/**
 * Finds phone numbers in an SMS. Codes, dates and amounts are shorter than ten
 * digits, so only longer runs or ones with a country code count.
 */
export const splitNumbers = (body: string): TextPart[] => {
  const parts: TextPart[] = [];
  let end = 0;

  const pattern = new RegExp(CANDIDATE);
  for (let match = pattern.exec(body); match; match = pattern.exec(body)) {
    const start = match.index;
    const complete = COMPLETE.exec(match[0])?.[0] ?? "";
    const text = countDigits(complete) >= 10 ? complete : match[0];
    const number = normalizeNumber(text);
    const digits = countDigits(number);
    const touchesText =
      /[\w/]/.test(body[start - 1] ?? "") ||
      /[\w/]/.test(body[start + text.length] ?? "");
    if (!number || digits < 10 || digits > 13 || touchesText) continue;

    if (start > end)
      parts.push({ start: end, text: body.slice(end, start), number: null });
    parts.push({ start, text, number });
    end = start + text.length;
    // What was cut off can itself be the beginning of another number.
    pattern.lastIndex = end;
  }

  if (end < body.length)
    parts.push({ start: end, text: body.slice(end), number: null });
  return parts;
};

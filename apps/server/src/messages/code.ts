const KEYWORD =
  /验证码|校验码|动态码|确认码|驗證碼|verification|security code|passcode|\bcode\b|\botp\b|\bpin\b/i;
/**
 * Four to eight digits that are not part of a longer number, amount or date.
 * A hyphen is only allowed after a letter, as in Google's `G-204518`.
 */
const CANDIDATE =
  /(?<![\d.,:/+*])(?<!(?<![A-Za-z])-)\d{4,8}(?![\d:/]|[.,-]\d)/g;

/** Finds the one-time code in an SMS: the candidate closest to a keyword. */
export const extractCode = (body: string) => {
  const keyword = KEYWORD.exec(body);
  if (!keyword) return null;

  const start = keyword.index;
  const end = start + keyword[0].length;
  const distance = (match: RegExpExecArray) =>
    match.index >= end
      ? match.index - end
      : start - (match.index + match[0].length);

  const [closest] = [...body.matchAll(CANDIDATE)].sort(
    (a, b) => distance(a) - distance(b),
  );

  return closest?.[0] ?? null;
};

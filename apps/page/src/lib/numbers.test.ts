import { expect, test } from "bun:test";
import { splitNumbers } from "@page/lib/numbers";

const numbersIn = (body: string) =>
  splitNumbers(body).flatMap(({ number }) => number ?? []);

test.each([
  ["请致电 +1 (212) 555-0100 咨询", ["+12125550100"]],
  ["快递员 13800000000，或 021-55550100 转 2", ["13800000000", "02155550100"]],
])("finds the numbers in %p", (body, expected) => {
  expect(numbersIn(body)).toEqual(expected);
});

test.each([
  "验证码 482913，5 分钟内有效",
  "您的代码是 12345678",
  "2027-01-01 08:30 到账 1,234.50 元",
  "https://example.test/t/13800000000",
  "订单 20270101123456789",
])("does not mistake %p for a phone number", (body) => {
  expect(numbersIn(body)).toEqual([]);
});

test("keeps the text complete and in order", () => {
  const body = "a 13800000000\nb +12125550100";
  const parts = splitNumbers(body);
  expect(parts.map(({ text }) => text).join("")).toBe(body);
  for (const { start, text } of parts)
    expect(body.slice(start, start + text.length)).toBe(text);
});

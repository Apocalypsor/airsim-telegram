import { expect, test } from "bun:test";
import { splitNumbers } from "@page/lib/numbers";

const numbersIn = (body: string) =>
  splitNumbers(body).flatMap(({ number }) => number ?? []);

test.each([
  ["请致电 +1 (212) 555-0100 咨询", ["+12125550100"]],
  ["快递员 13800000000，或 021-55550100 转 2", ["13800000000", "02155550100"]],
  ["请联系13800138000 2号楼", ["13800138000"]],
  ["请联系 138 0013 8000 2号楼", ["13800138000"]],
  ["Call 212-555-0100 24 hours", ["2125550100"]],
  ["Call +1 (212) 555-0100 24 hours", ["+12125550100"]],
  ["客服 400-800-8888 9:00-18:00", ["4008008888"]],
  ["13800138000 13900139000", ["13800138000", "13900139000"]],
  ["+44 7911 123 456", ["+447911123456"]],
  ["+33 6 12 34 56 78", ["+33612345678"]],
])("finds the numbers in %p", (body, expected) => {
  expect(numbersIn(body)).toEqual(expected);
});

test.each([
  "验证码 482913，5 分钟内有效",
  "您的代码是 12345678",
  "2027-01-01 08:30 到账 1,234.50 元",
  "https://example.test/t/13800000000",
  "订单 20270101123456789",
  "卡号 6222 0200 1234 5678 901",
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

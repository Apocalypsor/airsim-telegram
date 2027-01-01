import { expect, test } from "bun:test";
import { extractCode } from "@server/messages/code";

test.each([
  ["【银行】验证码 482913，5分钟内有效", "482913"],
  ["Your verification code is 7391. Don't share it.", "7391"],
  ["G-204518 is your Google verification code.", "204518"],
  ["尾号1234的卡消费500.00元，验证码：889900", "889900"],
  ["Use code 00412 to log in. Call 18005550123 for help", "00412"],
])("finds the code in %p", (body, code) => {
  expect(extractCode(body)).toBe(code);
});

test.each([
  ["会议改到 2027 年 1430 房间"],
  ["请拨打 18005550123 获取验证码"],
  ["Order 12345 has shipped"],
  ["验证码已失效，请重新获取"],
])("finds nothing in %p", (body) => {
  expect(extractCode(body)).toBeNull();
});

import { expect, test } from "bun:test";
import { dialPadPath, launchPath } from "@page/lib/launch";
import { defaultParseSearch } from "@tanstack/react-router";

const open = (query: Record<string, string>) => {
  const path = launchPath(`?${new URLSearchParams(query)}`);
  const [pathname, search] = path?.split("?") ?? [];
  return path && { pathname, search: defaultParseSearch(search ?? "") };
};

test("a call button opens the call", () => {
  expect(launchPath("?call=0b6f3f0a-1111-4222-8333-444455556666")).toBe(
    "/call/0b6f3f0a-1111-4222-8333-444455556666",
  );
});

test.each(["+12125550100", "10086", "招商银行", "A&B=C/1 #2", ""])(
  "a conversation with %p keeps the exact peer",
  (peer) => {
    expect(open({ phone: "p1", peer })).toEqual({
      pathname: "/chat",
      search: { phone: "p1", peer },
    });
  },
);

test("calling back fills in the dial pad", () => {
  expect(open({ phone: "p1", dial: "+12125550100" })).toEqual({
    pathname: "/calls",
    search: { view: "dial", phone: "p1", number: "+12125550100" },
  });
});

test("a dial that needs a reload comes back to the filled-in dial pad", () => {
  const [pathname, search] = dialPadPath({
    phoneId: "p1",
    sim: "SIM 2",
    number: "10086",
  }).split("?");
  expect(pathname).toBe("/calls");
  expect(defaultParseSearch(search ?? "")).toEqual({
    view: "dial",
    phone: "p1",
    sim: "SIM 2",
    number: "10086",
  });
});

test("the messages button opens the messages", () => {
  expect(launchPath("?tab=messages")).toBe("/messages");
});

test("a button in a group opens the same conversation", () => {
  const query = new URLSearchParams({ phone: "p1", peer: "+12125550100" });
  const word = Buffer.from(query.toString()).toString("base64url");
  expect(launchPath(`?tgWebAppStartParam=${word}`)).toBe(
    launchPath(`?${query}`),
  );
});

test.each([
  "",
  "?",
  "?tab=unknown",
  "?phone=p1",
  "?peer=10086",
  "?tgWebAppStartParam=*",
])("%p is an ordinary start", (query) => {
  expect(launchPath(query)).toBeNull();
});

import { expect, test } from "bun:test";
import { tl } from "@mtcute/bun";
import { troubleOf } from "@server/caller/account";

test("tells what only the owner can fix from what may pass", () => {
  const { RpcError } = tl;
  expect(troubleOf(new RpcError(401, "AUTH_KEY_UNREGISTERED"))).toBe("login");
  expect(troubleOf(new RpcError(401, "SESSION_REVOKED"))).toBe("login");
  expect(troubleOf(new RpcError(401, "USER_DEACTIVATED_BAN"))).toBe("login");
  expect(troubleOf(new RpcError(403, "USER_PRIVACY_RESTRICTED"))).toBe(
    "privacy",
  );
  expect(troubleOf(new RpcError(500, "CALL_OCCUPY_FAILED"))).toBeNull();
  expect(troubleOf(new Error("offline"))).toBeNull();
});

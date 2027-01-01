import { expect, test } from "bun:test";
import { pairingLink } from "@page/pair/link";

const open = (address: string) =>
  pairingLink(new URL(address) as unknown as Location);

test("hands the server and code to the app", () => {
  const link = open("https://sim.example.test/pair#01234567");
  expect(link).toMatchObject({ server: "sim.example.test", code: "0123 4567" });

  const app = new URL(link?.app ?? "");
  expect(app.protocol + app.host).toBe("airsim-telegram:pair");
  expect(app.searchParams.get("server")).toBe("https://sim.example.test");
  expect(app.searchParams.get("code")).toBe("01234567");
});

test.each(["", "#", "#1234", "#123456789", "#1234567x"])(
  "refuses an address ending in %p",
  (hash) => {
    expect(open(`https://sim.example.test/pair${hash}`)).toBeNull();
  },
);

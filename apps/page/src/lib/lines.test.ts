import { expect, test } from "bun:test";
import { lineHint, linesOf, pickLine } from "@page/lib/lines";
import type { Phone, Sim } from "@server/types";

const sim = (slot: number, fields: Partial<Sim> = {}): Sim => ({
  id: `s${slot}`,
  slot,
  label: "",
  number: "",
  carrier: "",
  signal: null,
  defaultVoice: false,
  defaultSms: false,
  ...fields,
});

const phone = (id: string, sims: Sim[], online = true): Phone => ({
  id,
  name: id,
  model: "",
  online,
  lastSeenAt: null,
  pairedAt: 1,
  battery: null,
  sims,
});

const dual = phone("moto", [
  sim(0, { defaultSms: true }),
  sim(1, { defaultVoice: true }),
]);
const single = phone("a52", [sim(0)]);

test("a line is its number, or where the SIM is when that is unknown", () => {
  const labels = (...phones: Phone[]) =>
    linesOf(phones).map(({ label }) => label);
  const moto = phone("moto", [
    sim(0, { number: "+12125550100", carrier: "T-Mobile" }),
    sim(1, { carrier: "AT&T" }),
  ]);
  const a52 = phone("a52", [sim(0, { number: "+12125550101" })]);

  expect(labels(moto)).toEqual(["+12125550100", "SIM 2 AT&T"]);
  expect(labels(moto, a52, single, phone("new", []))).toEqual([
    "+12125550100",
    "moto · SIM 2 AT&T",
    "+12125550101",
    "a52",
    "new",
  ]);
});

test("starts with the SIM the phone itself would use", () => {
  const lines = linesOf([dual]);
  expect(pickLine(lines, "voice", null)?.sim?.slot).toBe(1);
  expect(pickLine(lines, "sms", null)?.sim?.slot).toBe(0);
});

test("the last choice wins until it disappears", () => {
  const remembered = "moto|s0";
  expect(pickLine(linesOf([dual]), "voice", remembered)?.sim?.slot).toBe(0);
  expect(pickLine(linesOf([single]), "voice", remembered)?.phone.id).toBe(
    "a52",
  );
});

test("a phone that is online goes before one that is not", () => {
  const lines = linesOf([phone("old", [sim(0)], false), single]);
  expect(pickLine(lines, "voice", null)?.phone.id).toBe("a52");
});

test("says where something came from only when there is a choice", () => {
  const from = (phoneId: string, sim: string, simNumber = "") => ({
    phoneId,
    sim,
    simNumber,
  });
  expect(lineHint([single], from("a52", "SIM 1", "+12125550100"))).toBe("");
  expect(lineHint([dual], from("moto", "SIM 1", "+12125550100"))).toBe(
    "SIM 1 +12125550100",
  );
  expect(lineHint([single, dual], from("a52", "", "+12125550100"))).toBe(
    "SIM +12125550100",
  );

  expect(lineHint([dual], from("moto", "SIM 1"))).toBe("SIM 1");
  expect(lineHint([single, dual], from("a52", "SIM 1"))).toBe("a52");
  expect(lineHint([single, dual], from("moto", "SIM 2"))).toBe("moto · SIM 2");
});

test("names the card a record went through, not the one in its slot now", () => {
  const moto = phone("moto", [
    sim(0, { number: "+12125550111", carrier: "giffgaff" }),
    sim(1, { number: "+1 212 555 0100", carrier: "Tello" }),
  ]);
  const hint = (sim: string, simNumber: string) =>
    lineHint([moto], { phoneId: "moto", sim, simNumber });

  expect(hint("SIM 2", "+12125550100")).toBe("SIM 2 Tello +1 212 555 0100");
  expect(hint("", "+12125550100")).toBe("SIM 2 Tello +1 212 555 0100");
  // It was in the other slot then.
  expect(hint("SIM 1", "+12125550100")).toBe("SIM 1 Tello +1 212 555 0100");
  // That card is gone.
  expect(hint("SIM 1", "+12125550122")).toBe("SIM 1 +12125550122");
});

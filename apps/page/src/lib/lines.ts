import type { Call, Phone, Sim } from "@server/types";

/** One way to call or text: a phone, or one SIM of a phone with several. */
export interface Line {
  key: string;
  phone: Phone;
  /** Only set when the phone has a choice. */
  sim: Sim | null;
  /** Its own number, or the phone and SIM when the SIM does not tell. */
  label: string;
}

type Purpose = "voice" | "sms";

/** The name the server stores with messages and calls. */
export const simName = ({ slot }: Sim) => (slot >= 0 ? `SIM ${slot + 1}` : "");

export const simTitle = (sim: Sim) =>
  [simName(sim), sim.carrier || sim.label].filter(Boolean).join(" ") ||
  "SIM 卡";

export const linesOf = (phones: Phone[]): Line[] =>
  phones.flatMap((phone): Line[] => {
    if (phone.sims.length < 2) {
      const label = phone.sims[0]?.number || phone.name;
      return [{ key: phone.id, phone, sim: null, label }];
    }

    const name = phones.length > 1 ? phone.name : "";
    return phone.sims.map((sim) => ({
      key: `${phone.id}|${sim.id}`,
      phone,
      sim,
      label: sim.number || [name, simTitle(sim)].filter(Boolean).join(" · "),
    }));
  });

/** The remembered line if it still exists, otherwise the phone's own default. */
export const pickLine = (
  lines: Line[],
  purpose: Purpose,
  remembered: string | null,
): Line | undefined =>
  lines.find(({ key }) => key === remembered) ??
  lines.find(
    ({ phone, sim }) =>
      phone.online &&
      (!sim || (purpose === "voice" ? sim.defaultVoice : sim.defaultSms)),
  ) ??
  lines.find(({ phone }) => phone.online) ??
  lines[0];

/**
 * The SIM and own number a call or message went through, or the phone and SIM
 * when the number is unknown. Nothing when there is only one possibility.
 */
export const lineHint = (
  phones: Phone[],
  { phoneId, sim, simNumber }: Pick<Call, "phoneId" | "sim" | "simNumber">,
) => {
  const phone = phones.find(({ id }) => id === phoneId);
  const severalSims = phone !== undefined && phone.sims.length > 1;
  if (simNumber && (phones.length > 1 || severalSims)) {
    // Told by its number, because another card can take over the slot.
    const digits = simNumber.replace(/\D/g, "");
    const card = phone?.sims.find(
      ({ number }) => number.replace(/\D/g, "") === digits,
    );
    return [
      sim || (card && simName(card)) || "SIM",
      card?.carrier || card?.label,
      card?.number || simNumber,
    ]
      .filter(Boolean)
      .join(" ");
  }

  return [phones.length > 1 && phone?.name, severalSims && sim]
    .filter(Boolean)
    .join(" · ");
};

/** The details of a call through this line. */
export const callThrough = ({ phone, sim }: Line, number: string) => ({
  phoneId: phone.id,
  number,
  sim: sim ? simName(sim) : "",
  simNumber: (sim ?? phone.sims[0])?.number ?? "",
  ...(sim ? { simId: sim.id } : {}),
});

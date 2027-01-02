import type { Battery, Sim } from "@server/types";

const MAX_SIMS = 8;
const MAX_TEXT = 512;

/** Heartbeats come from our own app but are still bounded before storage. */
export const parseSims = (value: unknown): Sim[] => {
  if (!Array.isArray(value)) return [];

  const sims = new Map<string, Sim>();

  for (const raw of value.slice(0, MAX_SIMS)) {
    if (!isRecord(raw) || !text(raw.id)) continue;

    const signal = isRecord(raw.signal) ? raw.signal.level : null;

    sims.set(text(raw.id), {
      id: text(raw.id),
      slot: Number.isSafeInteger(raw.slot_index) ? Number(raw.slot_index) : -1,
      label: text(raw.label),
      ...(typeof raw.custom_name === "string"
        ? { customName: text(raw.custom_name) }
        : {}),
      number: text(raw.number),
      carrier: text(raw.carrier_name),
      signal:
        typeof signal === "number" && signal >= 0 && signal <= 4
          ? signal
          : null,
      defaultVoice: raw.is_default_voice === true,
      defaultSms: raw.is_default_sms === true,
    });
  }

  return [...sims.values()];
};

export const parseBattery = (value: unknown): Battery | null => {
  if (!isRecord(value) || typeof value.charging !== "boolean") return null;

  const percent = Number(value.percent);
  if (!Number.isInteger(percent) || percent < 0 || percent > 100) return null;

  return { percent, charging: value.charging };
};

export const simLabel = (slot: number) => (slot >= 0 ? `SIM ${slot + 1}` : "");

/**
 * The SIM behind a label. Without a label it can only be told when the phone
 * has a single SIM.
 */
export const findSim = (sims: Sim[], label: string) => {
  const matches = label
    ? sims.filter(({ slot }) => simLabel(slot) === label)
    : sims;
  return matches.length === 1 ? matches[0] : undefined;
};

/** The own number behind a label. */
export const simNumber = (sims: Sim[], label: string) =>
  findSim(sims, label)?.number ?? "";

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null;

const text = (value: unknown) =>
  typeof value === "string" && value.length <= MAX_TEXT ? value : "";

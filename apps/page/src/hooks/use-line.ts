import { type Line, linesOf, pickLine, simName } from "@page/lib/lines";
import type { Phone } from "@server/types";
import { useState } from "react";

interface Preference {
  phoneId?: string;
  /** As stored with messages and calls, like `SIM 1`. */
  sim?: string;
}

/**
 * The phone and SIM to use, remembered per purpose between visits. What the
 * situation calls for wins until the user chooses something else.
 */
export const useLine = (
  purpose: "voice" | "sms",
  phones: Phone[],
  { phoneId, sim }: Preference = {},
) => {
  const storageKey = `line:${purpose}`;
  const [chosen, setChosen] = useState<string | null>(null);

  const lines = linesOf(phones);
  const remembered = localStorage.getItem(storageKey);
  const suits = (line: Line) =>
    (!phoneId || line.phone.id === phoneId) &&
    (!sim || (line.sim !== null && simName(line.sim) === sim));
  const suitable = phoneId || sim ? lines.filter(suits) : [];

  const line =
    lines.find(({ key }) => key === chosen) ??
    pickLine(suitable, purpose, remembered) ??
    pickLine(lines, purpose, remembered);

  const choose = (key: string) => {
    localStorage.setItem(storageKey, key);
    setChosen(key);
  };

  return { lines, line, choose };
};

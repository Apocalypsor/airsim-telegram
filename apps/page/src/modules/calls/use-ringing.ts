import { telegram } from "@page/lib/telegram";
import { useEffect } from "react";

const INTERVAL_MS = 1500;

/** Vibrates while it rings. A page is not allowed to make sound by itself. */
export const useRinging = (active: boolean) =>
  useEffect(() => {
    if (!active) return;
    telegram.feedback("warning");
    const timer = setInterval(() => telegram.feedback("warning"), INTERVAL_MS);
    return () => clearInterval(timer);
  }, [active]);

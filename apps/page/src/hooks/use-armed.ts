import { useLayoutEffect, useRef, useSyncExternalStore } from "react";

/** Longer than a double tap, shorter than anyone needs to read a screen. */
const SETTLE_MS = 600;

let armed = true;
let timer: ReturnType<typeof setTimeout> | undefined;
const listeners = new Set<() => void>();

const setArmed = (next: boolean) => {
  armed = next;
  for (const listener of listeners) listener();
};

const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => listeners.delete(listener);
};

/**
 * Buttons that start, answer or end a real call do nothing right after the
 * screen has changed under the finger: that tap was meant for what was there
 * before. Pass the result as `aria-disabled` and check it in the handler.
 */
export const useArmed = () => useSyncExternalStore(subscribe, () => armed);

/** Reports that something else is on screen whenever `surface` changes. */
export const useSurface = (surface: string) => {
  const shown = useRef<string>(undefined);

  useLayoutEffect(() => {
    if (shown.current === surface) return;
    shown.current = surface;
    clearTimeout(timer);
    setArmed(false);
    timer = setTimeout(() => setArmed(true), SETTLE_MS);
  }, [surface]);
};

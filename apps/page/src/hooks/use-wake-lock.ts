import { usePageVisible } from "@page/hooks/use-page-visible";
import { useEffect } from "react";

/** Keeps the screen on. The system drops the lock whenever the page hides. */
export const useWakeLock = (active: boolean) => {
  const visible = usePageVisible();

  useEffect(() => {
    if (!active || !visible || !("wakeLock" in navigator)) return;

    const lock = navigator.wakeLock.request("screen").catch(() => null);
    return () => void lock.then((held) => held?.release());
  }, [active, visible]);
};

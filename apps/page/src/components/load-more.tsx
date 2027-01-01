import { cn } from "cn";
import { useEffect, useEffectEvent, useRef } from "react";

interface LoadMoreProps {
  /** The end of the list this is placed at. */
  edge: "top" | "bottom";
  enabled: boolean;
  onReach: () => void;
}

/**
 * Loads the next page shortly before the end of a list is reached. The marker
 * extends into the list, because a margin would not work in nested scrolling.
 */
export const LoadMore = ({ edge, enabled, onReach }: LoadMoreProps) => {
  const ref = useRef<HTMLDivElement>(null);
  const reach = useEffectEvent(onReach);

  useEffect(() => {
    if (!enabled || !ref.current) return;
    const observer = new IntersectionObserver(([entry]) => {
      if (entry?.isIntersecting) reach();
    });
    observer.observe(ref.current);
    return () => observer.disconnect();
  }, [enabled]);

  return (
    <div aria-hidden="true" className="pointer-events-none relative">
      <div
        ref={ref}
        className={cn(
          "absolute h-100 w-px",
          edge === "top" ? "top-0" : "bottom-0",
        )}
      />
    </div>
  );
};

import { telegram } from "@page/lib/telegram";
import { cn } from "cn";
import { useRef } from "react";

interface KeypadProps {
  onPress: (key: string) => void;
  /** Called instead of `onPress` when 0 is held. */
  onHoldZero?: () => void;
  className?: string;
}

const KEYS = [
  ["1", ""],
  ["2", "ABC"],
  ["3", "DEF"],
  ["4", "GHI"],
  ["5", "JKL"],
  ["6", "MNO"],
  ["7", "PQRS"],
  ["8", "TUV"],
  ["9", "WXYZ"],
  ["*", ""],
  ["0", "+"],
  ["#", ""],
] as const;

const HOLD_MS = 450;

export const Keypad = ({ onPress, onHoldZero, className }: KeypadProps) => {
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined);
  const held = useRef(false);

  const startHold = (key: string) => {
    held.current = false;
    clearTimeout(timer.current);
    if (key !== "0" || !onHoldZero) return;
    timer.current = setTimeout(() => {
      held.current = true;
      telegram.feedback("select");
      onHoldZero();
    }, HOLD_MS);
  };

  const press = (key: string) => {
    clearTimeout(timer.current);
    // The click that ends a long press is not another press.
    if (held.current) {
      held.current = false;
      return;
    }
    telegram.feedback("tap");
    onPress(key);
  };

  return (
    <div
      className={cn(
        "grid grid-cols-3 justify-items-center gap-x-6 gap-y-3 select-none short:gap-y-2",
        className,
      )}
    >
      {KEYS.map(([key, letters]) => (
        <button
          key={key}
          type="button"
          aria-label={key}
          onPointerDown={() => startHold(key)}
          onPointerLeave={() => clearTimeout(timer.current)}
          onPointerCancel={() => clearTimeout(timer.current)}
          onContextMenu={(event) => event.preventDefault()}
          onClick={() => press(key)}
          className="flex size-18 short:size-14 flex-col items-center justify-center rounded-full bg-secondary text-[30px] short:text-[26px] leading-none font-normal outline-none transition-colors [-webkit-touch-callout:none] focus-visible:ring-3 focus-visible:ring-ring/50 active:bg-foreground/20"
        >
          {key}
          {letters && (
            <span
              className={cn(
                "mt-1 short:mt-0.5 font-medium text-muted-foreground",
                key === "0"
                  ? "text-base leading-3"
                  : "text-[10px] tracking-widest",
              )}
            >
              {letters}
            </span>
          )}
        </button>
      ))}
    </div>
  );
};

import { useArmed } from "@page/hooks/use-armed";
import { cn } from "cn";
import type { LucideIcon } from "lucide-react";

interface RoundButtonProps {
  icon: LucideIcon;
  label: string;
  tone?: "neutral" | "answer" | "end";
  /** For switches: whether it is on. */
  pressed?: boolean;
  disabled?: boolean;
  onClick: () => void;
}

const TONES = {
  neutral:
    "bg-secondary text-secondary-foreground aria-pressed:bg-foreground aria-pressed:text-background",
  answer: "bg-success text-success-foreground [&_svg]:fill-current",
  // A handset lying down, as on every phone.
  end: "bg-destructive text-destructive-foreground [&_svg]:rotate-[135deg] [&_svg]:fill-current",
};

/** The large buttons of a call, with their name below. */
export const RoundButton = ({
  icon: Icon,
  label,
  tone = "neutral",
  pressed,
  disabled,
  onClick,
}: RoundButtonProps) => {
  const armed = useArmed() || tone === "neutral";

  return (
    <div className="flex w-22 flex-col items-center gap-2 short:gap-1">
      <button
        type="button"
        aria-label={label}
        aria-pressed={pressed}
        disabled={disabled}
        aria-disabled={!armed}
        onClick={() => armed && onClick()}
        className={cn(
          "grid size-18 place-items-center short:size-14 rounded-full outline-none transition focus-visible:ring-3 focus-visible:ring-ring/50 active:scale-95 disabled:opacity-40",
          TONES[tone],
        )}
      >
        <Icon className="size-7" strokeWidth={tone === "neutral" ? 1.8 : 0} />
      </button>
      <span aria-hidden="true" className="text-[13px] text-muted-foreground">
        {label}
      </span>
    </div>
  );
};

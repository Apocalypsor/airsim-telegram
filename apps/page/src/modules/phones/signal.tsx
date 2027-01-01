import { cn } from "cn";

const BARS = ["h-1.5", "h-2.5", "h-3.5", "h-4.5"];

/** Signal strength as on a phone's status bar. */
export const Signal = ({ level }: { level: number | null }) => {
  if (level === null)
    return <span className="text-[13px] text-muted-foreground">信号未知</span>;

  return (
    <span
      role="img"
      aria-label={level === 0 ? "没有信号" : `信号 ${level} 格，共 4 格`}
      className="flex items-end gap-0.5"
    >
      {BARS.map((height, index) => (
        <span
          key={height}
          className={cn(
            "w-1 rounded-full",
            height,
            index < level ? "bg-foreground" : "bg-foreground/20",
          )}
        />
      ))}
    </span>
  );
};

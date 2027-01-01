import { Button } from "@page/components/ui/button";
import { copyText } from "@page/lib/clipboard";
import { formatClock } from "@page/lib/format";
import { splitNumbers } from "@page/lib/numbers";
import type { Message } from "@server/types";
import { cn } from "cn";

interface BubbleProps {
  message: Message;
  /** Which SIM it went through, when that is not obvious. */
  hint: string;
  /** False when the next bubble says the same about time and SIM. */
  showDetails: boolean;
  onNumber: (number: string) => void;
  /** Missing when this message was already sent again. */
  onRetry: (() => void) | undefined;
}

export const Bubble = ({
  message,
  hint,
  showDetails,
  onNumber,
  onRetry,
}: BubbleProps) => {
  const { body, direction, status, error, at } = message;
  const outgoing = direction === "out";
  const failed = status === "failed";

  return (
    <div
      className={cn(
        "flex flex-col gap-1",
        outgoing ? "items-end" : "items-start",
      )}
    >
      <div
        className={cn(
          "relative max-w-[82%] rounded-[20px] px-3.5 py-2 transition-opacity active:opacity-80",
          outgoing
            ? "rounded-br-md bg-primary text-primary-foreground"
            : "rounded-bl-md bg-secondary text-secondary-foreground",
          failed && "bg-destructive/12 text-foreground",
        )}
      >
        {/* Covers the bubble, so that numbers in the text stay tappable. */}
        <button
          type="button"
          aria-label="复制短信"
          className="absolute inset-0 rounded-[inherit]"
          onClick={() => copyText(body)}
        />
        <p className="pointer-events-none relative text-base leading-[1.4] wrap-anywhere whitespace-pre-wrap">
          {splitNumbers(body).map(({ start, text, number }) =>
            number ? (
              <button
                key={start}
                type="button"
                className="pointer-events-auto underline underline-offset-3"
                onClick={() => onNumber(number)}
              >
                {text}
              </button>
            ) : (
              text
            ),
          )}
        </p>
      </div>
      {(showDetails || status === "sending") && (
        <p className="flex items-center gap-1.5 px-1.5 text-xs text-muted-foreground tabular-nums">
          {hint && <span>{hint}</span>}
          <time>{formatClock(at)}</time>
          {outgoing && !failed && (
            <span>{status === "sending" ? "正在发送" : "已发送"}</span>
          )}
        </p>
      )}
      {failed && (
        <div className="flex max-w-[82%] items-center gap-2 pl-1.5">
          <p className="text-[13px] text-destructive">{error || "没有发出"}</p>
          {onRetry && (
            <Button variant="secondary" size="sm" onClick={onRetry}>
              重试
            </Button>
          )}
        </div>
      )}
    </div>
  );
};

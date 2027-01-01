import { useNow } from "@page/hooks/use-now";
import { formatTimer } from "@page/lib/format";

export const CallTimer = ({ since }: { since: number }) => (
  <span className="tabular-nums">{formatTimer(useNow(500) - since)}</span>
);

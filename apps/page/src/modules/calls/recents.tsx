import { LoadMore } from "@page/components/load-more";
import {
  EmptyState,
  ErrorState,
  ListSkeleton,
} from "@page/components/page-state";
import { useCallsQuery } from "@page/hooks/use-calls-query";
import { usePhones } from "@page/hooks/use-session-query";
import { useStartCall } from "@page/hooks/use-start-call";
import { formatListTime } from "@page/lib/format";
import { callThrough, lineHint, linesOf, simName } from "@page/lib/lines";
import { normalizeNumber } from "@page/lib/numbers";
import { callerName, describeCall } from "@page/modules/calls/describe";
import type { Call, Phone as PhoneType } from "@server/types";
import { cn } from "cn";
import { Phone, PhoneIncoming, PhoneMissed, PhoneOutgoing } from "lucide-react";

export const Recents = () => {
  const phones = usePhones();
  const query = useCallsQuery();
  const calls = query.data?.pages.flat();

  if (!calls)
    return query.error ? (
      <ErrorState error={query.error} onRetry={() => void query.refetch()} />
    ) : (
      <ListSkeleton />
    );

  if (calls.length === 0)
    return (
      <EmptyState
        icon={Phone}
        title="还没有通话"
        description="打出和接到的电话会记在这里。"
      />
    );

  return (
    <>
      <ul className="pb-4">
        {calls.map((call) => (
          <li key={call.id}>
            <CallRow call={call} phones={phones} />
          </li>
        ))}
      </ul>
      <LoadMore
        edge="bottom"
        enabled={query.hasNextPage && !query.isFetching}
        onReach={() => void query.fetchNextPage()}
      />
    </>
  );
};

const CallRow = ({ call, phones }: { call: Call; phones: PhoneType[] }) => {
  const startCall = useStartCall();
  const number = normalizeNumber(call.number);
  const missed = call.outcome === "missed";
  const Icon = missed
    ? PhoneMissed
    : call.direction === "in"
      ? PhoneIncoming
      : PhoneOutgoing;

  // Call back the way the call came, if that SIM is still there.
  const lines = linesOf(phones.filter(({ id }) => id === call.phoneId));
  const line =
    lines.find(({ sim }) => sim && simName(sim) === call.sim) ?? lines[0];

  return (
    <button
      type="button"
      disabled={!number || !line || call.phase !== "ended"}
      onClick={() => line && startCall(callThrough(line, number, call.name))}
      className="flex min-h-17 w-full items-center gap-3.5 px-5 py-2.5 text-left outline-none transition-colors focus-visible:bg-accent enabled:active:bg-accent"
    >
      <Icon
        aria-hidden="true"
        className={cn(
          "size-5 shrink-0",
          missed ? "text-destructive" : "text-muted-foreground",
        )}
        strokeWidth={1.8}
      />
      <span className="flex min-w-0 flex-1 flex-col gap-0.5">
        <span
          className={cn(
            "truncate text-[17px] font-medium",
            missed && "text-destructive",
          )}
        >
          {number && <span className="sr-only">回拨 </span>}
          {callerName(call)}
        </span>
        <span className="truncate text-[13px] text-muted-foreground">
          {[
            describeCall(call),
            call.name && call.number,
            lineHint(phones, call.phoneId, call.sim),
          ]
            .filter(Boolean)
            .join(" · ")}
        </span>
      </span>
      <time className="shrink-0 text-[13px] text-muted-foreground tabular-nums">
        {formatListTime(call.at)}
      </time>
    </button>
  );
};

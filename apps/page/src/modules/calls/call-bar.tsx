import { calls } from "@page/app/services";
import { CallTimer } from "@page/modules/calls/call-timer";
import { callerName } from "@page/modules/calls/describe";
import type { Call } from "@server/types";
import { Link } from "@tanstack/react-router";
import { Phone } from "lucide-react";

const LABELS = { ringing: "来电", dialing: "正在拨号", active: "通话中" };

/** The way back to a call while looking at something else. */
export const CallBar = ({ call }: { call: Call }) => (
  <Link
    to="/call/$id"
    params={{ id: call.id }}
    className="flex min-h-11 shrink-0 items-center gap-2.5 bg-success px-5 text-[15px] font-medium text-success-foreground"
  >
    <Phone aria-hidden="true" className="size-4 fill-current" strokeWidth={0} />
    <span className="min-w-0 flex-1 truncate">{callerName(call)}</span>
    {call.phase !== "ended" && (
      <span>
        {calls.isWaiting(call)
          ? "对方在等，点这里回到通话"
          : LABELS[call.phase]}
      </span>
    )}
    {call.phase === "active" && call.answeredAt !== null && (
      <CallTimer since={call.answeredAt} />
    )}
  </Link>
);

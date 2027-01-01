import { formatDuration } from "@page/lib/format";
import type { Call } from "@server/types";

export const callerName = ({ name, number }: Call) =>
  name || number || "未知号码";

/** What became of a call, for the list and the end of a call. */
export const describeCall = (call: Call) => {
  const incoming = call.direction === "in";

  if (call.phase === "ringing") return "正在响铃";
  if (call.phase === "dialing") return "正在拨号";
  if (call.phase === "active")
    return call.answeredOn === "phone" ? "正在手机上通话" : "通话中";

  switch (call.outcome) {
    case "missed":
      return "未接来电";
    case "rejected":
      return "已拒接";
    case "unanswered":
      return "没有接通";
    case "failed":
      return "拨号失败";
    case "lost":
      return "手机断开了连接";
    default:
      return [
        incoming
          ? call.answeredOn === "phone"
            ? "在手机上接听"
            : "呼入"
          : "呼出",
        call.answeredAt !== null &&
          call.endedAt !== null &&
          formatDuration(call.endedAt - call.answeredAt),
      ]
        .filter(Boolean)
        .join(" · ");
  }
};

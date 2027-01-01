import type { Call, Message, Phone } from "@server/types";

const MAX_LENGTH = 4096;

export const callerOf = ({ name, number }: Pick<Call, "name" | "number">) =>
  [name, number].filter(Boolean).join(" · ") || "未知号码";

export const callText = (call: Call, phone: Phone | undefined) => {
  const line = [phone?.name, call.sim].filter(Boolean).join(" · ");
  return [callTitle(call), callerOf(call), ownNumber(call) || line]
    .filter(Boolean)
    .join("\n");
};

export const messageText = (message: Message) => {
  const sender = message.name
    ? `${message.name}（${message.peer}）`
    : message.peer || "未知号码";
  const title = [`💬 ${sender}`, ownNumber(message) || message.sim]
    .filter(Boolean)
    .join(" · ");
  const text = `${title}\n\n${message.body}`;

  return text.length > MAX_LENGTH ? `${text.slice(0, MAX_LENGTH - 1)}…` : text;
};

export const formatDuration = (milliseconds: number) => {
  const seconds = Math.max(0, Math.round(milliseconds / 1000));
  const parts = [Math.floor(seconds / 60) % 60, seconds % 60];
  const hours = Math.floor(seconds / 3600);
  if (hours > 0) parts.unshift(hours);

  return parts.map((part) => String(part).padStart(2, "0")).join(":");
};

/** Named, because the number of the other party stands right next to it. */
const ownNumber = ({ simNumber }: Pick<Call, "simNumber">) =>
  simNumber && `本机 ${simNumber}`;

const callTitle = (call: Call) => {
  if (call.phase === "ringing") return "📞 来电";
  if (call.phase === "active")
    return call.answeredOn === "phone" ? "📞 已在手机上接听" : "📞 通话中";

  switch (call.outcome) {
    case "missed":
      return "📵 未接来电";
    case "rejected":
      return "🚫 已拒接";
    case "lost":
      return "⚠️ 手机断开，通话已结束";
    default:
      return call.answeredAt && call.endedAt
        ? `☎️ 通话结束 · ${formatDuration(call.endedAt - call.answeredAt)}`
        : "☎️ 通话结束";
  }
};

import { simLabel } from "@server/phones/telemetry";
import type { Call, Message, Phone } from "@server/types";

const MAX_LENGTH = 4096;

export const callerOf = ({ name, number }: Pick<Call, "name" | "number">) =>
  [name, number].filter(Boolean).join(" · ") || "未知号码";

export const callText = (call: Call, phone: Phone | undefined) => {
  const line = [phone?.name, call.sim].filter(Boolean).join(" · ");
  return [callTitle(call), callerOf(call), ownLine(call, phone) || line]
    .filter(Boolean)
    .join("\n");
};

export const messageText = (message: Message, phone: Phone | undefined) => {
  const sender = message.name
    ? `${message.name}（${message.peer}）`
    : message.peer || "未知号码";
  const title = [`💬 ${sender}`, ownLine(message, phone) || message.sim]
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

/**
 * The SIM and its number, like `SIM 2 Tello +12125550100`. The card is told by
 * its number, because another one can take over the slot.
 */
const ownLine = (
  { sim, simNumber }: Pick<Call, "sim" | "simNumber">,
  phone: Phone | undefined,
) => {
  if (!simNumber) return "";

  const digits = simNumber.replace(/\D/g, "");
  const card = phone?.sims.find(
    ({ number }) => number.replace(/\D/g, "") === digits,
  );
  return [
    sim || (card && simLabel(card.slot)) || "SIM",
    card?.carrier || card?.label,
    card?.number || simNumber,
  ]
    .filter(Boolean)
    .join(" ");
};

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

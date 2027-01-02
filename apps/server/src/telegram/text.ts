import { simLabel } from "@server/phones/telemetry";
import type { Call, Message, Phone } from "@server/types";

const MAX_LENGTH = 4096;

export const callerOf = ({ name, number }: Pick<Call, "name" | "number">) =>
  [name, number].filter(Boolean).join(" · ") || "未知号码";

export const callText = (call: Call, phone: Phone | undefined) => {
  const line = [phone?.name, call.sim].filter(Boolean).join(" · ");
  return [
    callTitle(call),
    callerOf(call),
    ownLine(call, phone) || line,
    call.outcome === "failed" && call.error,
  ]
    .filter(Boolean)
    .join("\n");
};

/** An SMS written in the Mini App, for the topic that misses it otherwise. */
export const sentText = ({ body }: Message) =>
  `📤 已发短信\n\n${body}`.slice(0, MAX_LENGTH);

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

export const lostText = (phone: Phone, awayMs: number) => {
  const { battery } = phone;
  return [
    `⚠️ ${phone.name} 掉线了`,
    simsOf(phone),
    `已经 ${formatAway(awayMs)}没连上，收不到来电提醒，也打不了电话。新短信等它连上后补发。`,
    battery &&
      `掉线前电量 ${battery.percent}%${battery.charging ? "，正在充电" : ""}`,
  ]
    .filter(Boolean)
    .join("\n");
};

export const backText = (phone: Phone, awayMs: number) =>
  [`✅ ${phone.name} 又连上了`, simsOf(phone), `这次掉线 ${formatAway(awayMs)}`]
    .filter(Boolean)
    .join("\n");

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

  const name = simOf({ sim, simNumber }, phone) || "SIM";
  return `${name} ${cardOf(simNumber, phone)?.number || simNumber}`;
};

const simOf = (
  { sim, simNumber }: Pick<Call, "sim" | "simNumber">,
  phone: Phone | undefined,
) => {
  const card = cardOf(simNumber, phone);
  return [sim || (card && simLabel(card.slot)), card?.carrier || card?.label]
    .filter(Boolean)
    .join(" ");
};

const cardOf = (simNumber: string, phone: Phone | undefined) => {
  const digits = simNumber.replace(/\D/g, "");
  if (!digits) return undefined;
  return phone?.sims.find(({ number }) => number.replace(/\D/g, "") === digits);
};

/**
 * What the iPhone shows while the second account calls: who it is, and which
 * SIM they called.
 */
export const callerTitle = (call: Call, phone: Phone | undefined) => ({
  firstName: call.name || call.number || "未知号码",
  lastName: simOf(call, phone) && `· ${simOf(call, phone)}`,
});

/** Tells two phones of the same model apart. */
const simsOf = ({ sims }: Phone) =>
  sims
    .map(({ slot, carrier, label }) =>
      [simLabel(slot), carrier || label].filter(Boolean).join(" "),
    )
    .join("、");

const formatAway = (milliseconds: number) => {
  const minutes = Math.max(1, Math.round(milliseconds / 60_000));
  const hours = Math.floor(minutes / 60);
  return [hours && `${hours} 小时`, minutes % 60 && `${minutes % 60} 分钟`]
    .filter(Boolean)
    .join(" ");
};

const callTitle = (call: Call) => {
  if (call.phase === "ringing") return "📞 来电";
  if (call.phase === "active")
    return call.answeredOn === "phone" ? "📞 已在手机上接听" : "📞 通话中";

  const { answeredAt, endedAt } = call;
  const duration =
    answeredAt && endedAt && ` · ${formatDuration(endedAt - answeredAt)}`;

  switch (call.outcome) {
    case "missed":
      return "📵 未接来电";
    case "rejected":
      return "🚫 已拒接";
    case "lost":
      return "⚠️ 手机断开，通话已结束";
    case "failed":
      return "⚠️ 电话没有拨出";
    case "unanswered":
      return "📤 拨出，没有接通";
    default:
      return `${call.direction === "in" ? "☎️ 通话结束" : "📤 拨出"}${duration || ""}`;
  }
};

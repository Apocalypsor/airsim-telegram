const DAY_MS = 24 * 60 * 60_000;

const formatter = (options: Intl.DateTimeFormatOptions) =>
  new Intl.DateTimeFormat("zh-CN", options);

const clock = formatter({ hour: "2-digit", minute: "2-digit", hour12: false });
const weekday = formatter({ weekday: "short" });
const monthDay = formatter({ month: "long", day: "numeric" });
const monthDayWeekday = formatter({
  month: "long",
  day: "numeric",
  weekday: "short",
});
const shortDate = formatter({
  year: "numeric",
  month: "numeric",
  day: "numeric",
});
const fullDate = formatter({ year: "numeric", month: "long", day: "numeric" });

export const formatClock = (at: number) => clock.format(at);

/** Compact, for lists: the time today, then the day, then the date. */
export const formatListTime = (at: number, now = Date.now()) => {
  const days = daysBetween(at, now);
  if (days <= 0) return clock.format(at);
  if (days === 1) return "昨天";
  if (days < 7) return weekday.format(at);
  return sameYear(at, now) ? monthDay.format(at) : shortDate.format(at);
};

/** For the separators inside a conversation. */
export const formatDay = (at: number, now = Date.now()) => {
  const days = daysBetween(at, now);
  if (days <= 0) return "今天";
  if (days === 1) return "昨天";
  return sameYear(at, now) ? monthDayWeekday.format(at) : fullDate.format(at);
};

export const isSameDay = (left: number, right: number) =>
  daysBetween(left, right) === 0;

/** `01:05` or `1:02:03`. */
export const formatTimer = (milliseconds: number) => {
  const total = Math.max(0, Math.floor(milliseconds / 1000));
  const seconds = String(total % 60).padStart(2, "0");
  const minutes = String(Math.floor(total / 60) % 60).padStart(2, "0");
  const hours = Math.floor(total / 3600);
  return hours > 0 ? `${hours}:${minutes}:${seconds}` : `${minutes}:${seconds}`;
};

export const formatDuration = (milliseconds: number) => {
  const total = Math.max(1, Math.round(milliseconds / 1000));
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor(total / 60) % 60;
  const seconds = total % 60;
  return [
    hours > 0 && `${hours} 小时`,
    minutes > 0 && `${minutes} 分`,
    hours === 0 && seconds > 0 && `${seconds} 秒`,
  ]
    .filter(Boolean)
    .join(" ");
};

export const formatAgo = (at: number, now = Date.now()) => {
  const minutes = Math.floor((now - at) / 60_000);
  if (minutes < 1) return "刚刚";
  if (minutes < 60) return `${minutes} 分钟前`;
  return minutes < 24 * 60
    ? `${Math.floor(minutes / 60)} 小时前`
    : formatListTime(at, now);
};

const startOfDay = (at: number) => new Date(at).setHours(0, 0, 0, 0);

const daysBetween = (at: number, now: number) =>
  Math.round((startOfDay(now) - startOfDay(at)) / DAY_MS);

const sameYear = (left: number, right: number) =>
  new Date(left).getFullYear() === new Date(right).getFullYear();

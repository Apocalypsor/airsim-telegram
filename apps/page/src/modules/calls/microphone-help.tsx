import { telegram } from "@page/lib/telegram";
import type { MicrophoneProblem } from "@page/modules/calls/audio/microphone";
import type { CallState } from "@page/modules/calls/call-controller";

const ASKED_AGAIN = "如果刚才点了“不允许”，关闭这个页面重新打开，会再问一次。";
/** Telegram's web clients remember a refusal and never ask again. */
const BOT_PROFILE =
  "点聊天顶上的机器人名字，在资料页里允许麦克风，再回来重试。";

const SETTINGS: Record<string, string> = {
  ios: `打开 iPhone 的“设置 → 隐私与安全性 → 麦克风”，允许 Telegram。${ASKED_AGAIN}`,
  android: `在系统设置里找到 Telegram，打开“权限 → 麦克风”。${ASKED_AGAIN}`,
  web: BOT_PROFILE,
  weba: BOT_PROFILE,
  webk: BOT_PROFILE,
};

const describe = (problem: MicrophoneProblem) => {
  switch (problem) {
    case "denied":
      return {
        title: "没有麦克风权限",
        steps:
          SETTINGS[telegram.platform] ??
          `在系统设置里允许 Telegram 使用麦克风。${ASKED_AGAIN}`,
      };
    case "missing":
      return {
        title: "没有找到麦克风",
        steps: "请接上麦克风或耳机后再试。",
      };
    case "busy":
      return {
        title: "麦克风打不开",
        steps: "可能有别的应用正在用它，比如另一通电话。结束后再试。",
      };
    case "unsupported":
      return {
        title: "这里不能通话",
        steps: "当前的 Telegram 版本不支持网页通话，请更新后再试。",
      };
  }
};

/** Why nothing was answered or dialled, and what to do about it. */
export const MicrophoneHelp = ({
  problem,
  action,
}: {
  problem: MicrophoneProblem;
  action: CallState["action"];
}) => {
  const { title, steps } = describe(problem);

  return (
    <div
      role="alert"
      className="w-full max-w-sm rounded-2xl bg-destructive/10 px-4 py-3.5 text-left"
    >
      <p className="font-semibold text-destructive">
        {title}，
        {action === "join"
          ? "声音接不过来"
          : action === "dial"
            ? "没有拨出"
            : "没有接听"}
      </p>
      <p className="mt-1 text-[15px] leading-snug">{steps}</p>
    </div>
  );
};

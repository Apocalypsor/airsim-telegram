import { FullPageNotice } from "@page/app/full-page-notice";
import { useLiveStatus } from "@page/hooks/use-call";
import { useSessionQuery } from "@page/hooks/use-session-query";
import { isUnauthorized } from "@page/lib/request-error";
import { telegram } from "@page/lib/telegram";
import type { PropsWithChildren } from "react";

/** Telegram's proof of identity expires after a day; only reopening renews it. */
export const AuthGate = ({ children }: PropsWithChildren) => {
  const status = useLiveStatus();
  const { error } = useSessionQuery();

  if (status === "unauthorized" || isUnauthorized(error))
    return (
      <FullPageNotice
        title="登录已失效"
        description="为了安全，每次打开只在一天内有效，而且只认机器人的主人。请关闭后从 Telegram 重新打开。"
        action={{ label: "关闭", run: telegram.close }}
      />
    );

  return children;
};

import { useThreadsQuery } from "@page/hooks/use-threads-query";
import { telegram } from "@page/lib/telegram";
import { Link, useLocation } from "@tanstack/react-router";
import { MessageSquareText, Phone, Smartphone } from "lucide-react";

const TABS = [
  { to: "/messages", title: "短信", icon: MessageSquareText },
  { to: "/calls", title: "电话", icon: Phone },
  { to: "/phones", title: "手机", icon: Smartphone },
] as const;

export const TabBar = () => {
  const { pathname } = useLocation();
  const { data: threads = [] } = useThreadsQuery();
  const unread = threads.reduce((sum, thread) => sum + thread.unread, 0);

  return (
    <div
      role="tablist"
      aria-label="主导航"
      className="grid shrink-0 grid-cols-3 border-t bg-background pb-safe-bottom"
    >
      {TABS.map(({ to, title, icon: Icon }) => (
        <Link
          key={to}
          to={to}
          role="tab"
          aria-label={title}
          aria-selected={pathname === to}
          onClick={() => telegram.feedback("select")}
          className="flex h-14 flex-col items-center justify-center gap-0.5 text-xs font-medium text-muted-foreground outline-none transition-colors focus-visible:bg-accent aria-selected:text-primary"
        >
          <span className="relative">
            <Icon className="size-6" strokeWidth={1.8} />
            {to === "/messages" && unread > 0 && (
              <span className="absolute -top-1 left-3.5 min-w-4.5 rounded-full bg-destructive px-1 text-center text-[11px] leading-4.5 font-semibold text-destructive-foreground tabular-nums">
                {unread > 99 ? "99+" : unread}
              </span>
            )}
          </span>
          {title}
        </Link>
      ))}
    </div>
  );
};

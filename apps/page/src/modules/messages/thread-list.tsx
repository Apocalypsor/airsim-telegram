import {
  EmptyState,
  ErrorState,
  ListSkeleton,
  NoPhoneState,
} from "@page/components/page-state";
import { Screen } from "@page/components/screen";
import { Button } from "@page/components/ui/button";
import { useSessionQuery } from "@page/hooks/use-session-query";
import { useThreadsQuery } from "@page/hooks/use-threads-query";
import { formatListTime } from "@page/lib/format";
import { lineHint } from "@page/lib/lines";
import type { Phone, Thread } from "@server/types";
import { Link, useNavigate } from "@tanstack/react-router";
import { cn } from "cn";
import { MessageSquareText, SquarePen } from "lucide-react";

export const ThreadList = () => {
  const navigate = useNavigate();
  const session = useSessionQuery();
  const threads = useThreadsQuery();
  const phones = session.data?.phones ?? [];

  const write = () => navigate({ to: "/new" });
  const error = session.error ?? threads.error;

  const content = () => {
    if (session.data && phones.length === 0)
      return <NoPhoneState icon={MessageSquareText} />;
    if (session.data && threads.data?.length === 0)
      return (
        <EmptyState
          icon={MessageSquareText}
          title="还没有短信"
          description="手机收到的新短信会出现在这里。"
        >
          <Button onClick={write}>写短信</Button>
        </EmptyState>
      );
    if (session.data && threads.data)
      return (
        <ul className="pb-4">
          {threads.data.map((thread) => (
            <li key={`${thread.phoneId}|${thread.peer}`}>
              <ThreadRow thread={thread} phones={phones} />
            </li>
          ))}
        </ul>
      );
    if (error)
      return (
        <ErrorState
          error={error}
          onRetry={() => {
            void session.refetch();
            void threads.refetch();
          }}
        />
      );
    return <ListSkeleton />;
  };

  return (
    <Screen
      title="短信"
      actions={
        phones.length > 0 &&
        threads.data?.length !== 0 && (
          <Button
            variant="ghost"
            size="icon"
            aria-label="写短信"
            className="text-primary"
            onClick={write}
          >
            <SquarePen />
          </Button>
        )
      }
    >
      {content()}
    </Screen>
  );
};

const ThreadRow = ({ thread, phones }: { thread: Thread; phones: Phone[] }) => {
  const { lastMessage: last, peer, unread } = thread;
  const title = thread.name || peer || "未知发件人";
  const subtitle = [
    thread.name && peer,
    lineHint(phones, thread.phoneId, last.sim),
  ]
    .filter(Boolean)
    .join(" · ");

  return (
    <Link
      to="/chat"
      search={{ phone: thread.phoneId, peer }}
      className="relative flex min-h-19 flex-col justify-center gap-0.5 px-5 py-2.5 outline-none transition-colors focus-visible:bg-accent active:bg-accent"
    >
      <span className="flex items-baseline gap-2">
        <span
          className={cn(
            "min-w-0 flex-1 truncate text-[17px]",
            unread > 0 ? "font-semibold" : "font-medium",
          )}
        >
          {title}
        </span>
        <time className="shrink-0 text-[13px] text-muted-foreground tabular-nums">
          {formatListTime(last.at)}
        </time>
      </span>
      {subtitle && (
        <span className="truncate text-[13px] text-muted-foreground">
          {subtitle}
        </span>
      )}
      <span className="flex items-center gap-2">
        <span
          className={cn(
            "min-w-0 flex-1 truncate text-[15px]",
            unread > 0 ? "text-foreground" : "text-muted-foreground",
          )}
        >
          {last.status === "failed" ? (
            <span className="text-destructive">没有发出：</span>
          ) : (
            last.direction === "out" && "我："
          )}
          {last.body}
        </span>
        {unread > 0 && (
          <span className="min-w-5 shrink-0 rounded-full bg-primary px-1.5 text-center text-xs leading-5 font-semibold text-primary-foreground tabular-nums">
            {unread > 99 ? "99+" : unread}
            <span className="sr-only"> 条未读</span>
          </span>
        )}
      </span>
    </Link>
  );
};

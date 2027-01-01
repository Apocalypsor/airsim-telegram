import { LoadMore } from "@page/components/load-more";
import { ErrorState } from "@page/components/page-state";
import { Button } from "@page/components/ui/button";
import { Skeleton } from "@page/components/ui/skeleton";
import { useLine } from "@page/hooks/use-line";
import { useMessagesQuery } from "@page/hooks/use-messages-query";
import {
  type Draft,
  useDrafts,
  useSendMessage,
} from "@page/hooks/use-send-message";
import { usePhones } from "@page/hooks/use-session-query";
import { formatDay, isSameDay } from "@page/lib/format";
import { lineHint, simName } from "@page/lib/lines";
import { normalizeNumber } from "@page/lib/numbers";
import { isUncertain } from "@page/lib/request-error";
import { Bubble } from "@page/modules/messages/bubble";
import { Composer } from "@page/modules/messages/composer";
import { useMarkRead } from "@page/modules/messages/use-mark-read";
import type { Message } from "@server/types";
import { Navigate, useNavigate } from "@tanstack/react-router";
import { cn } from "cn";
import { Phone as PhoneIcon } from "lucide-react";
import { Fragment } from "react";

interface ConversationProps {
  phoneId: string;
  peer: string;
}

/** Messages closer together than this share one line of details. */
const GROUP_MS = 3 * 60_000;

export const Conversation = ({ phoneId, peer }: ConversationProps) => {
  const navigate = useNavigate();
  const phones = usePhones();
  const messages = useMessagesQuery(phoneId, peer);
  const drafts = useDrafts(phoneId, peer);
  const { send, retry } = useSendMessage();
  useMarkRead(phoneId, peer);

  const phone = phones.find(({ id }) => id === phoneId);
  const stored = messages.data?.pages.flat() ?? [];
  const name = stored[0]?.name ?? "";
  const number = normalizeNumber(peer);

  // Answering through the SIM that received it is what people expect.
  const receivedOn = stored.find(({ direction }) => direction === "in")?.sim;
  const { lines, line, choose } = useLine(
    "sms",
    phone ? [phone] : [],
    receivedOn ? { sim: receivedOn } : {},
  );
  const simId = line?.sim ? { simId: line.sim.id } : {};

  // The server may know this number with a different prefix.
  const moved = drafts.find(({ message }) => message && message.peer !== peer);
  if (moved?.message)
    return (
      <Navigate
        to="/chat"
        search={{ phone: phoneId, peer: moved.message.peer }}
        replace
      />
    );

  /** Calling takes another tap there. */
  const openDialPad = (number: string) =>
    navigate({
      to: "/calls",
      search: {
        view: "dial",
        phone: phoneId,
        number,
        ...(line?.sim ? { sim: simName(line.sim) } : {}),
      },
    });

  const [latest] = stored;
  const source = latest ? lineHint(phones, latest) : phone?.name;

  const replaced = new Set(drafts.map(({ draft }) => draft.retryOf));
  const storedIds = new Set(stored.map(({ id }) => id));
  const timeline = [
    ...stored.toReversed().map((message) => ({
      message,
      onRetry: replaced.has(message.id)
        ? undefined
        : () =>
            send({
              phoneId,
              to: peer,
              body: message.body,
              retryOf: message.id,
              ...simId,
            }),
    })),
    ...drafts
      .filter(({ draft, message }) => !message && !storedIds.has(draft.id))
      .map(({ draft, error }) => ({
        message: toMessage(draft, error),
        onRetry: () => retry(draft, error),
      })),
  ];

  return (
    <main className="flex min-h-0 flex-1 flex-col">
      <header className="shrink-0 border-b">
        <div className="mx-auto flex h-15 max-w-2xl items-center gap-2 pr-2 pl-5">
          <div className="min-w-0 flex-1">
            <h1 className="truncate text-[17px] leading-tight font-semibold">
              {name || peer || "未知发件人"}
            </h1>
            <p className="truncate text-[13px] text-muted-foreground">
              {[name && peer, phones.length > 1 && source]
                .filter(Boolean)
                .join(" · ")}
            </p>
          </div>
          {number && line && (
            <Button
              variant="ghost"
              size="icon"
              aria-label="打电话"
              className="text-primary"
              onClick={() => openDialPad(number)}
            >
              <PhoneIcon />
            </Button>
          )}
        </div>
      </header>

      {/* Reversed, so it stays at the newest message while older ones load. */}
      <div className="flex min-h-0 flex-1 flex-col-reverse overflow-y-auto overscroll-contain">
        <div
          role="log"
          aria-label="短信记录"
          aria-busy={messages.isPending}
          className="mx-auto flex w-full max-w-2xl flex-col px-4 pb-4"
        >
          <LoadMore
            edge="top"
            enabled={messages.hasNextPage && !messages.isFetching}
            onReach={() => void messages.fetchNextPage()}
          />
          {messages.isPending && <ConversationSkeleton />}
          {messages.error && !messages.data && (
            <ErrorState
              error={messages.error}
              onRetry={() => void messages.refetch()}
            />
          )}
          {messages.data && timeline.length === 0 && (
            <p className="py-10 text-center text-[15px] text-muted-foreground">
              还没有短信，写第一条吧
            </p>
          )}
          {timeline.map(({ message, onRetry }, index) => {
            const previous = timeline[index - 1]?.message;
            const next = timeline[index + 1]?.message;
            const newDay = !previous || !isSameDay(previous.at, message.at);

            return (
              <Fragment key={message.id}>
                {newDay && (
                  <h2 className="pt-5 pb-2 text-center text-[13px] font-medium text-muted-foreground">
                    {formatDay(message.at)}
                  </h2>
                )}
                <div
                  className={cn(
                    !newDay &&
                      (isGrouped(previous, message) ? "mt-1" : "mt-3.5"),
                  )}
                >
                  <Bubble
                    message={message}
                    hint={phone ? lineHint([phone], message) : ""}
                    showDetails={!next || !isGrouped(message, next)}
                    onNumber={openDialPad}
                    onRetry={onRetry}
                  />
                </div>
              </Fragment>
            );
          })}
        </div>
      </div>

      {phone && !phone.online && (
        <p className="shrink-0 bg-muted px-5 py-2 text-center text-sm text-muted-foreground">
          {phone.name} 不在线，现在发不出短信
        </p>
      )}
      {phone &&
        (number ? (
          <Composer
            lines={lines}
            line={line}
            onChooseLine={choose}
            onSend={(body) => send({ phoneId, to: number, body, ...simId })}
          />
        ) : (
          <p className="shrink-0 border-t px-5 pt-4 pb-[calc(var(--safe-bottom)+1rem)] text-center text-[15px] text-muted-foreground">
            这个发件人没有号码，不能回复
          </p>
        ))}
    </main>
  );
};

const UNCERTAIN = "连不上服务器，不确定有没有发出。重试不会重复发送";

const isGrouped = (earlier: Message, later: Message) =>
  earlier.direction === later.direction &&
  earlier.sim === later.sim &&
  earlier.simNumber === later.simNumber &&
  earlier.status !== "failed" &&
  later.at - earlier.at < GROUP_MS;

const toMessage = (draft: Draft, error: Error | null): Message => ({
  id: draft.id,
  phoneId: draft.phoneId,
  peer: draft.to,
  name: "",
  direction: "out",
  body: draft.body,
  sim: "",
  simNumber: "",
  status: error ? "failed" : "sending",
  error: error && (isUncertain(error) ? UNCERTAIN : error.message),
  at: draft.at,
});

const ConversationSkeleton = () => (
  <div aria-hidden="true" className="flex flex-col gap-4 pt-6">
    <Skeleton className="h-10 w-3/5 rounded-[20px]" />
    <Skeleton className="h-16 w-3/4 rounded-[20px]" />
    <Skeleton className="h-10 w-2/5 self-end rounded-[20px]" />
    <Skeleton className="h-10 w-1/2 rounded-[20px]" />
  </div>
);

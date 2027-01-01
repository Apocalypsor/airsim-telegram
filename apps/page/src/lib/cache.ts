import type { Call, Message, Phone, ServerEvent, Thread } from "@server/types";
import type {
  InfiniteData,
  QueryClient,
  QueryKey,
} from "@tanstack/react-query";

export interface Session {
  botUsername: string;
  phones: Phone[];
}

/** Lists are loaded newest first, each page continuing below the last one. */
export type Pages<T> = InfiniteData<T[], string | undefined>;

interface Dated {
  id: string;
  at: number;
}

export const keys = {
  session: ["session"],
  threads: ["threads"],
  messages: (phoneId: string, peer: string) => ["messages", phoneId, peer],
  calls: ["calls"],
  call: (id: string) => ["call", id],
} satisfies Record<string, QueryKey | ((...parts: string[]) => QueryKey)>;

/** Applies what the server reported to everything already on screen. */
export const applyEvent = (client: QueryClient, event: ServerEvent) => {
  switch (event.type) {
    case "ready":
      // Whatever happened while disconnected was missed.
      void client.invalidateQueries();
      break;
    case "phone":
      patch<Session>(client, keys.session, (session) => ({
        ...session,
        phones: upsertPhone(session.phones, event.phone),
      }));
      break;
    case "phone.removed":
      removePhone(client, event.id);
      break;
    case "message":
      putMessage(client, event.message);
      break;
    case "call":
      putCall(client, event.call);
      break;
  }
};

export const putMessage = (client: QueryClient, message: Message) => {
  patch<Pages<Message>>(
    client,
    keys.messages(message.phoneId, message.peer),
    (pages) => upsertPaged(pages, message, newerMessage),
  );
  patch<Thread[]>(client, keys.threads, (threads) =>
    upsertThread(threads, message),
  );
};

export const putCall = (client: QueryClient, call: Call) => {
  client.setQueryData<Call>(keys.call(call.id), (known) =>
    known ? newerCall(known, call) : call,
  );
  restart(client, keys.call(call.id));
  patch<Pages<Call>>(client, keys.calls, (pages) =>
    upsertPaged(pages, call, newerCall),
  );
};

export const clearUnread = (
  client: QueryClient,
  phoneId: string,
  peer: string,
) =>
  patch<Thread[]>(client, keys.threads, (threads) =>
    threads.map((thread) =>
      thread.phoneId === phoneId && thread.peer === peer
        ? { ...thread, unread: 0 }
        : thread,
    ),
  );

/**
 * The answer to a request can arrive after the events it caused. Messages and
 * calls only ever move forward, so an earlier state is an outdated one.
 */
const newerMessage = (known: Message, next: Message) =>
  next.status === "sending" ? known : next;

const PROGRESS = { ringing: 0, dialing: 0, active: 1, ended: 2 };

const newerCall = (known: Call, next: Call) =>
  PROGRESS[next.phase] < PROGRESS[known.phase] ? known : next;

const patch = <T>(
  client: QueryClient,
  queryKey: QueryKey,
  update: (data: T) => T,
) => {
  client.setQueryData<T>(queryKey, (data) => data && update(data));
  restart(client, queryKey);
};

/**
 * A request that is on its way may have been answered before the change, so it
 * is asked again. `invalidateQueries` would not do that for a first load.
 */
const restart = (client: QueryClient, queryKey: QueryKey) => {
  const query = client.getQueryCache().find({ queryKey, exact: true });
  if (query?.state.fetchStatus !== "fetching") return;
  void query.cancel({ silent: true });
  // Whoever shows the query also shows its error.
  query.fetch().catch(() => {});
};

const removePhone = (client: QueryClient, id: string) => {
  patch<Session>(client, keys.session, (session) => ({
    ...session,
    phones: session.phones.filter((phone) => phone.id !== id),
  }));
  patch<Thread[]>(client, keys.threads, (threads) =>
    threads.filter(({ phoneId }) => phoneId !== id),
  );
  patch<Pages<Call>>(client, keys.calls, (data) => ({
    ...data,
    pages: data.pages.map((page) => page.filter((c) => c.phoneId !== id)),
  }));
  client.removeQueries({ queryKey: ["messages", id], type: "inactive" });
};

const upsertPhone = (phones: Phone[], phone: Phone) =>
  [...phones.filter(({ id }) => id !== phone.id), phone].sort((a, b) =>
    a.name < b.name ? -1 : a.name > b.name ? 1 : 0,
  );

const upsertThread = (threads: Thread[], message: Message): Thread[] => {
  const known = threads.find(
    ({ phoneId, peer }) => phoneId === message.phoneId && peer === message.peer,
  );
  const last = known?.lastMessage;
  const latest = !last
    ? message
    : last.id === message.id
      ? newerMessage(last, message)
      : isNewer(message, last)
        ? message
        : last;
  const arrived = message.direction === "in" && last?.id !== message.id;

  const thread: Thread = {
    phoneId: message.phoneId,
    peer: message.peer,
    name: latest.name,
    unread: (known?.unread ?? 0) + (arrived ? 1 : 0),
    lastMessage: latest,
  };

  return [...threads.filter((other) => other !== known), thread].sort((a, b) =>
    isNewer(a.lastMessage, b.lastMessage) ? -1 : 1,
  );
};

const upsertPaged = <T extends Dated>(
  data: Pages<T>,
  item: T,
  newer: (known: T, next: T) => T,
): Pages<T> => {
  const replace = (index: number, change: (page: T[]) => T[]) => ({
    ...data,
    pages: data.pages.map((page, i) => (i === index ? change(page) : page)),
  });

  const known = data.pages.findIndex((page) =>
    page.some(({ id }) => id === item.id),
  );
  if (known >= 0)
    return replace(known, (page) =>
      page.map((other) => (other.id === item.id ? newer(other, item) : other)),
    );

  const target = data.pages.findIndex((page) =>
    page.some((other) => isNewer(item, other)),
  );
  if (target >= 0)
    return replace(target, (page) => {
      const position = page.findIndex((other) => isNewer(item, other));
      return page.toSpliced(position, 0, item);
    });

  // Older than everything loaded. An empty last page means that there is
  // nothing below; otherwise it turns up when the user scrolls there.
  if (data.pages.at(-1)?.length !== 0) return data;
  return replace(Math.max(0, data.pages.length - 2), (page) => [...page, item]);
};

const isNewer = (left: Dated, right: Dated) =>
  left.at > right.at || (left.at === right.at && left.id > right.id);

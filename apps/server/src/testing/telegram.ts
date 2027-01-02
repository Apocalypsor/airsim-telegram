import { createHmac } from "node:crypto";

export interface SentMessage {
  message_id: number;
  chat_id: number;
  message_thread_id?: number;
  text: string;
  disable_notification?: boolean;
  reply_markup?: {
    inline_keyboard: {
      text: string;
      callback_data?: string;
      web_app?: { url: string };
      url?: string;
      copy_text?: { text: string };
    }[][];
  };
  /** Text of every edit, oldest first. */
  edits: string[];
  reaction?: string;
}

export interface FakeGroup {
  id: number;
  is_forum: boolean;
  can_manage_topics: boolean;
  /** The bot included, once it has been added. */
  members: number[];
  /** Names by thread ID. */
  topics: Map<number, string>;
}

interface Target {
  chat_id: number;
  message_thread_id?: number;
}

interface Origin {
  from?: number;
  replyTo?: number;
  /** The private chat with the sender unless told otherwise. */
  chat?: number;
  thread?: number | undefined;
}

export const BOT_ID = 42;

/** What the Bot API turns down with a 400. */
class Refusal extends Error {}

/** A Bot API that remembers what it was asked to do. */
export const startFakeTelegram = (
  ownerId: number,
  port = 0,
  group: FakeGroup = {
    id: -1001000000001,
    is_forum: true,
    can_manage_topics: true,
    members: [ownerId],
    topics: new Map(),
  },
) => {
  const messages: SentMessage[] = [];
  const answers: string[] = [];
  const calls: string[] = [];
  const updates: object[] = [];
  let wake = () => {};
  let nextUpdate = 1;
  /** Every chat counts its messages on its own. */
  const lastMessage = new Map<number, number>();
  const self = {
    id: BOT_ID,
    is_bot: true,
    first_name: "SIM",
    username: "test_sim_bot",
    has_main_web_app: true,
  };
  /** Method names that fail with 500 until removed. */
  const broken = new Set<string>();

  const numberMessage = (chat: number) => {
    const number = (lastMessage.get(chat) ?? 99) + 1;
    lastMessage.set(chat, number);
    return number;
  };
  const requireGroup = (chat: number) => {
    if (chat !== group.id || !group.members.includes(BOT_ID))
      throw new Refusal("chat not found");
  };
  const requireRights = (chat: number) => {
    requireGroup(chat);
    if (!group.can_manage_topics) throw new Refusal("not enough rights");
  };
  /** The limits of a group, which a private chat does not have. */
  const admit = (body: SentMessage) => {
    if (body.chat_id > 0) return;
    requireGroup(body.chat_id);
    if (body.message_thread_id && !group.topics.has(body.message_thread_id))
      throw new Refusal("message thread not found");
    if (body.reply_markup?.inline_keyboard.flat().some((key) => key.web_app))
      throw new Refusal("BUTTON_TYPE_INVALID");
  };

  const methods: Record<string, (body: never) => unknown> = {
    getMe: () => self,
    getChat: ({ chat_id }: Target) => {
      requireGroup(chat_id);
      return { id: group.id, type: "supergroup", is_forum: group.is_forum };
    },
    getChatMember: ({ chat_id, user_id }: Target & { user_id: number }) => {
      requireGroup(chat_id);
      if (!group.members.includes(user_id)) return { status: "left" };
      return user_id === BOT_ID
        ? {
            status: "administrator",
            can_manage_topics: group.can_manage_topics,
          }
        : { status: "member" };
    },
    getChatMemberCount: ({ chat_id }: Target) => {
      requireGroup(chat_id);
      return group.members.length;
    },
    createForumTopic: ({ chat_id, name }: Target & { name: string }) => {
      requireRights(chat_id);
      const message_thread_id = numberMessage(chat_id);
      group.topics.set(message_thread_id, name);
      return { message_thread_id, name, icon_color: 0 };
    },
    editForumTopic: ({
      chat_id,
      message_thread_id = 0,
      name,
    }: Target & { name: string }) => {
      requireRights(chat_id);
      group.topics.set(message_thread_id, name);
      return true;
    },
    sendMessage: (body: SentMessage) => {
      admit(body);
      const message_id = numberMessage(body.chat_id);
      messages.push({ ...body, message_id, edits: [] });
      return { message_id, date: 0, chat: { id: body.chat_id } };
    },
    editMessageText: (body: SentMessage) => {
      admit(body);
      const message = messages.find(
        ({ chat_id, message_id }) =>
          chat_id === body.chat_id && message_id === body.message_id,
      );
      if (!message) throw new Refusal("message to edit not found");
      message.edits.push(body.text);
      message.text = body.text;
      message.reply_markup = body.reply_markup;
      return true;
    },
    setMessageReaction: (body: {
      message_id: number;
      reaction: { emoji: string }[];
    }) => {
      reactions.set(body.message_id, body.reaction[0]?.emoji ?? "");
      return true;
    },
    answerCallbackQuery: (body: { text: string }) => {
      answers.push(body.text);
      return true;
    },
  };
  const reactions = new Map<number, string>();

  const server = Bun.serve({
    port,
    async fetch(request) {
      const method = new URL(request.url).pathname.split("/").at(-1) ?? "";
      const text = await request.text();
      const body = text ? JSON.parse(text) : {};

      if (broken.has(method))
        return Response.json(
          { ok: false, error_code: 500, description: "broken" },
          { status: 500 },
        );

      if (method === "getUpdates") {
        const pending = () =>
          updates.filter(
            (update) =>
              (update as { update_id: number }).update_id >= (body.offset ?? 0),
          );
        // Without a timeout the bot only confirms what it has seen.
        if (pending().length === 0 && body.timeout)
          await new Promise<void>((resolve) => {
            wake = resolve;
            request.signal.addEventListener("abort", () => resolve());
            setTimeout(resolve, 1_000);
          });
        return Response.json({ ok: true, result: pending() });
      }

      calls.push(method);
      try {
        const result = methods[method]?.(body as never) ?? true;
        return Response.json({ ok: true, result });
      } catch (error) {
        if (!(error instanceof Refusal)) throw error;
        const description = `Bad Request: ${error.message}`;
        return Response.json(
          { ok: false, error_code: 400, description },
          { status: 400 },
        );
      }
    },
  });

  const push = (update: object) => {
    updates.push({ update_id: nextUpdate++, ...update });
    wake();
  };
  const person = (id: number) => ({ id, is_bot: false, first_name: "Owner" });
  const describeChat = (id: number) =>
    id > 0
      ? { id, type: "private", first_name: "Owner" }
      : { id, type: "supergroup", title: "SIM", is_forum: true };
  /** Any message a person sends. */
  const send = (content: object, options: Origin = {}) => {
    const { from = ownerId, chat = from, thread } = options;
    const message_id = numberMessage(chat);
    // In a topic everything answers at least the message that opened it.
    const replyTo = options.replyTo ?? thread;
    push({
      message: {
        message_id,
        date: Math.floor(Date.now() / 1000),
        from: person(from),
        chat: describeChat(chat),
        ...(thread
          ? { message_thread_id: thread, is_topic_message: true }
          : {}),
        ...(replyTo
          ? {
              reply_to_message: {
                message_id: replyTo,
                date: 0,
                chat: describeChat(chat),
              },
            }
          : {}),
        ...content,
      },
    });
    return message_id;
  };
  /** Only the bot is told about itself in an update of its own. */
  const announceMember = (id: number, present: boolean, by: number) => {
    if (id !== BOT_ID)
      send(
        present
          ? { new_chat_members: [person(id)] }
          : { left_chat_member: person(id) },
        { from: id, chat: group.id },
      );
    else
      push({
        my_chat_member: {
          chat: describeChat(group.id),
          from: person(by),
          date: 0,
          old_chat_member: { user: self, status: "left" },
          new_chat_member: {
            user: self,
            status: present ? "administrator" : "left",
          },
        },
      });
  };

  return {
    url: `http://127.0.0.1:${server.port}`,
    messages,
    answers,
    calls,
    reactions,
    broken,
    self,
    group,
    send,
    write(text: string, options: Origin = {}) {
      const command = /^\/\w+(@\w+)?/.exec(text)?.[0];
      return send(
        {
          text,
          ...(command
            ? {
                entities: [
                  { type: "bot_command", offset: 0, length: command.length },
                ],
              }
            : {}),
        },
        options,
      );
    },
    enterGroup(id: number, by = ownerId) {
      group.members.push(id);
      announceMember(id, true, by);
    },
    leaveGroup(id: number, by = ownerId) {
      group.members.splice(group.members.indexOf(id), 1);
      announceMember(id, false, by);
    },
    /** What Telegram does when the last update was not confirmed. */
    repeatUpdate() {
      const { update_id: _, ...update } = updates.at(-1) as {
        update_id: number;
      };
      push(update);
    },
    /** A tap on a callback button. */
    press(data: string, from = ownerId, chat = from) {
      push({
        callback_query: {
          id: String(nextUpdate),
          from: person(from),
          chat_instance: "1",
          data,
          message: {
            message_id: 1,
            date: 0,
            chat: describeChat(chat),
          },
        },
      });
    },
    stop: () => server.stop(true),
  };
};

/** What Telegram hands to a Mini App opened by this user. */
export const signInitData = (
  userId: number,
  botToken: string,
  authDate = Math.floor(Date.now() / 1000),
) => {
  const fields = new URLSearchParams({
    auth_date: String(authDate),
    query_id: "test",
    user: JSON.stringify({ id: userId, first_name: "Owner" }),
  });
  const checkString = [...fields]
    .map(([name, value]) => `${name}=${value}`)
    .sort()
    .join("\n");
  const key = createHmac("sha256", "WebAppData").update(botToken).digest();
  fields.set(
    "hash",
    createHmac("sha256", key).update(checkString).digest("hex"),
  );

  return fields.toString();
};

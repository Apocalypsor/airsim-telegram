import { createHmac } from "node:crypto";

export interface SentMessage {
  message_id: number;
  text: string;
  disable_notification?: boolean;
  reply_markup?: {
    inline_keyboard: {
      text: string;
      callback_data?: string;
      web_app?: { url: string };
      copy_text?: { text: string };
    }[][];
  };
  /** Text of every edit, oldest first. */
  edits: string[];
  reaction?: string;
}

/** A Bot API that remembers what it was asked to do. */
export const startFakeTelegram = (ownerId: number, port = 0) => {
  const messages: SentMessage[] = [];
  const answers: string[] = [];
  const calls: string[] = [];
  const updates: object[] = [];
  let wake = () => {};
  let nextUpdate = 1;
  let nextMessage = 100;
  /** Method names that fail with 500 until removed. */
  const broken = new Set<string>();

  const methods: Record<string, (body: never) => unknown> = {
    getMe: () => ({
      id: 42,
      is_bot: true,
      first_name: "SIM",
      username: "test_sim_bot",
    }),
    sendMessage: (body: SentMessage) => {
      const message = { ...body, message_id: nextMessage++, edits: [] };
      messages.push(message);
      return { message_id: message.message_id, date: 0, chat: { id: ownerId } };
    },
    editMessageText: (body: SentMessage) => {
      const message = messages.find(
        ({ message_id }) => message_id === body.message_id,
      );
      if (!message) return null;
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
      const answer = methods[method];
      const result = answer ? answer(body as never) : true;
      if (result === null)
        return Response.json(
          { ok: false, error_code: 400, description: "message not found" },
          { status: 400 },
        );
      return Response.json({ ok: true, result });
    },
  });

  const push = (update: object) => {
    updates.push({ update_id: nextUpdate++, ...update });
    wake();
  };
  const person = (id: number) => ({ id, is_bot: false, first_name: "Owner" });

  return {
    url: `http://127.0.0.1:${server.port}`,
    messages,
    answers,
    calls,
    reactions,
    broken,
    /** A text message in the private chat with the bot. */
    write(text: string, options: { from?: number; replyTo?: number } = {}) {
      const from = options.from ?? ownerId;
      const message_id = nextMessage++;
      const command = /^\/\w+/.exec(text)?.[0];
      push({
        message: {
          message_id,
          date: Math.floor(Date.now() / 1000),
          from: person(from),
          chat: { id: from, type: "private", first_name: "Owner" },
          text,
          ...(command
            ? {
                entities: [
                  { type: "bot_command", offset: 0, length: command.length },
                ],
              }
            : {}),
          ...(options.replyTo
            ? {
                reply_to_message: {
                  message_id: options.replyTo,
                  date: 0,
                  chat: { id: from, type: "private" },
                },
              }
            : {}),
        },
      });
      return message_id;
    },
    /** What Telegram does when the last update was not confirmed. */
    repeatUpdate() {
      const { update_id: _, ...update } = updates.at(-1) as {
        update_id: number;
      };
      push(update);
    },
    /** A tap on a callback button. */
    press(data: string, from = ownerId) {
      push({
        callback_query: {
          id: String(nextUpdate),
          from: person(from),
          chat_instance: "1",
          data,
          message: {
            message_id: 1,
            date: 0,
            chat: { id: from, type: "private" },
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

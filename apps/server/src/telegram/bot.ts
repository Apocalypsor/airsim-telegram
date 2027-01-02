import type { Trouble } from "@server/caller/protocol";
import type { CallerService } from "@server/caller/service";
import type { CallService } from "@server/calls/service";
import type { Config } from "@server/config";
import type { AppDatabase } from "@server/db/client";
import type { Events } from "@server/events";
import { extractCode } from "@server/messages/code";
import type { MessageService } from "@server/messages/service";
import type { PhoneService } from "@server/phones/service";
import { persist } from "@server/telegram/persist";
import {
  backText,
  callerOf,
  callText,
  lostText,
  messageText,
  sentText,
} from "@server/telegram/text";
import {
  type Conversation,
  type TopicProblem,
  Topics,
} from "@server/telegram/topics";
import type { Call, Message } from "@server/types";
import { AppError } from "@server/utils/errors";
import { log } from "@server/utils/log";
import { normalizeNumber } from "@server/utils/number";
import { Bot, GrammyError, InlineKeyboard } from "grammy";

interface Services {
  config: Config;
  db: AppDatabase["orm"];
  events: Events;
  phones: PhoneService;
  messages: MessageService;
  calls: CallService;
  /** Null without a second account. */
  caller: CallerService | null;
}

interface Place {
  chat: number;
  /** The topic, in a group. */
  thread?: number | undefined;
}

interface Extras {
  quiet?: boolean;
  /** Buttons that open the Mini App depend on the chat they are in. */
  buttons?: (chat: number) => InlineKeyboard;
  replyTo?: number;
}

const REJECT = "reject:";
const UNCHANGED = "message is not modified";
/** An SMS older than this is being caught up on, which is no reason to ring. */
const RECENT_MS = 15 * 60_000;
const TROUBLES: Record<Trouble, string> = {
  login: "小号没有登录，或者登录失效了。请重新登录小号",
  owner: "小号还不认识你。请重新运行小号的登录命令，按提示给它发一条消息",
  privacy:
    "你的隐私设置不让小号打过来。在“隐私与安全 → 通话”里把小号加到“始终允许”",
};
const TOPIC_PROBLEMS: Record<TopicProblem, string> = {
  forum: "群里还没有打开“话题”。在群的编辑页里打开它",
  rights: "我在群里还没有“管理话题”权限。把我设为管理员，并打开这一项",
  members: "群里只能有你和我，别人能看到你的短信和验证码",
  app: "群里的按钮还打不开小程序。在 @BotFather 里给我启用 Main Mini App，地址填",
};
/** Any fixed UUID; it only keeps our IDs apart from other uses of UUIDv5. */
const REPLY_IDS = "6f0d8c1e-52a4-4f0b-9a53-0c6e1f7d2b48";

/**
 * The owner's private chat, and the group with a topic for every conversation
 * if there is one: notifications out, quick actions in.
 */
export class TelegramBot {
  username = "";
  private readonly bot: Bot;
  private readonly owner: number;
  private readonly botId: string;
  private readonly topics: Topics;
  /** Resolved once it is known who the bot is and whether the group works. */
  private readonly ready = Promise.withResolvers<void>();
  private readonly stopped = new AbortController();
  private announcing = false;
  /**
   * What concerns one call or phone goes out in order, so that an edit never
   * overtakes the send.
   */
  private readonly queues = new Map<string, Promise<void>>();
  /** Where the SMS that were written in Telegram came from, by their ID. */
  private readonly replies = new Map<string, Place & { message: number }>();

  constructor(private readonly services: Services) {
    const { config, events } = services;
    this.owner = config.ownerId;
    // The token begins with it.
    this.botId = config.botToken.split(":")[0] ?? "";
    this.bot = new Bot(config.botToken, {
      client: { apiRoot: config.telegramApiUrl },
    });
    this.bot.api.config.use(persist(this.stopped.signal));
    this.topics = new Topics(
      services.db,
      services.phones,
      this.bot.api,
      this.owner,
    );

    this.handleUpdates();

    events.on("call", (call) => {
      if (call.direction === "in") this.queueCall(call.id);
      // It started on screen, so only a topic has use for a record of it.
      else if (call.phase === "ended")
        this.enqueue(call.id, "call", () =>
          this.sendToTopic(
            conversationOf(call),
            callText(call, this.phoneOf(call)),
            { quiet: true, buttons: (chat) => this.callKeyboard(chat, call) },
          ),
        );
    });
    events.on("message", (message) => {
      if (message.direction === "in") void this.announceMessages();
      else this.reportOutgoing(message).catch(reportFailure("message"));
    });
    // Comes with every heartbeat, and for every phone soon after a start.
    events.on("phone", (phone) => {
      this.ready.promise
        .then(() => this.topics.refresh(phone))
        .catch(reportFailure("topics"));
    });
    events.on("phonePaired", (phone) => {
      this.say(
        `✅ 已绑定 ${phone.name}\n这台手机的来电和短信会发到${this.topics.usable ? "群里" : "这里"}。`,
      ).catch(reportFailure("paired"));
    });
    events.on("phoneLost", (phone, awayMs) => {
      this.enqueue(phone.id, "lost", () => this.say(lostText(phone, awayMs)));
    });
    events.on("phoneBack", (phone, awayMs) => {
      this.enqueue(phone.id, "back", () =>
        this.send({ chat: this.owner }, backText(phone, awayMs), {
          quiet: true,
        }),
      );
    });
    events.on("hangupUnconfirmed", (call) => {
      this.post(
        conversationOf(call),
        `⚠️ 手机没有确认挂断\n${callerOf(call)}\n请看一下手机，电话可能还没断。`,
      ).catch(reportFailure("hangup"));
    });
    events.on("callerFailed", (call, message) => {
      this.post(conversationOf(call), `⚠️ ${message}\n${callerOf(call)}`, {
        buttons: (chat) =>
          this.openButton(
            chat,
            call.phase === "ringing" ? "打开来电" : "回到通话",
            { call: call.id },
          ),
      }).catch(reportFailure("caller"));
    });
    events.on("callerTrouble", (trouble) => {
      this.say(
        `⚠️ ${TROUBLES[trouble]}\n在那之前，来电只发消息，不会打到你的 iPhone。`,
      ).catch(reportFailure("caller"));
    });
  }

  /** Runs until `stop` is called; rejects when Telegram refuses the bot. */
  async start() {
    try {
      await this.run();
    } catch (error) {
      // Being stopped while still connecting is not a failure.
      if (!this.stopped.signal.aborted) throw error;
    }
  }

  private async run() {
    await this.bot.init();
    this.username = this.bot.botInfo.username ?? "";
    log("telegram_started", { bot: this.username });
    await this.checkTopics().catch(reportFailure("topics"));
    this.ready.resolve();

    this.setUp().catch(reportFailure("setup"));
    // What a restart kept from reaching the chat.
    void this.announceMessages();
    for (const id of this.services.calls.unannounced()) this.queueCall(id);
    await this.bot.start({
      allowed_updates: ["message", "callback_query", "my_chat_member"],
    });
  }

  async stop() {
    this.stopped.abort();
    await this.bot.stop();
  }

  private async setUp() {
    await this.bot.api.setMyCommands([
      { command: "start", description: "打开面板" },
      { command: "pair", description: "绑定一台安卓手机" },
      { command: "topics", description: "按联系人分话题" },
    ]);
    await this.bot.api.setChatMenuButton({
      chat_id: this.owner,
      menu_button: {
        type: "web_app",
        text: "面板",
        web_app: { url: this.pageUrl() },
      },
    });
  }

  private handleUpdates() {
    const { calls, messages, phones, config } = this.services;
    const { topics } = this;

    // Whoever joins can read along, no matter who let them in.
    this.bot.on(
      ["message:new_chat_members", "message:left_chat_member"],
      async ({ chat }) => {
        if (chat.id === topics.group?.id) await this.checkTopics();
      },
    );
    // Turning on topics gives a small group another ID.
    this.bot.on("message:migrate_to_chat_id", async ({ chat, message }) => {
      if (chat.id === topics.group?.id)
        await this.checkTopics(message.migrate_to_chat_id);
    });

    this.bot.use(async (context, next) => {
      if (context.from?.id === this.owner) await next();
    });

    this.bot.on("my_chat_member", async ({ chat }) => {
      if (chat.type === "group" || chat.type === "supergroup")
        await this.checkTopics(chat.id);
    });

    // Telegram does not tell when topics or the Mini App are turned on.
    this.bot.command("topics", async (context) => {
      const { chat } = context;
      await topics.check(chat.type === "private" ? undefined : chat.id);
      await context.reply(this.topicsText(), {
        link_preview_options: { is_disabled: true },
        ...(topics.group
          ? {}
          : {
              reply_markup: new InlineKeyboard().url(
                "把我加进群",
                `https://t.me/${this.username}?startgroup&admin=manage_topics`,
              ),
            }),
      });
    });

    this.bot.use(async ({ chat }, next) => {
      if (chat && (chat.type === "private" || chat.id === topics.group?.id))
        await next();
    });

    const privately = this.bot.chatType("private");

    this.bot.command("start", async (context, next) => {
      const { chat, msg } = context;
      // A conversation is no place for commands.
      if (topics.at(chat.id, msg.message_thread_id)) return next();

      const inGroup = chat.type !== "private";
      await context.reply(
        phones.list().length === 0
          ? `还没有绑定手机，先${inGroup ? "在私聊里" : ""}发送 /pair 绑定一台。`
          : topics.usable
            ? "新短信和来电会发到群里，每个联系人一个话题。"
            : inGroup
              ? "这个群现在用不了，新短信和来电会发到私聊。发送 /topics 看原因。"
              : "新短信和来电会发到这里。回复某条短信，就能直接回信。",
        { reply_markup: this.openButton(chat.id, "打开") },
      );
    });

    privately.command("pair", async (context) => {
      const { code } = phones.codes.create();
      const { host } = new URL(config.publicUrl);
      const text = [
        "在安卓手机的 TeleSIM 里点“绑定 Telegram 机器人”，填入：",
        "",
        `服务器地址：${host}`,
        `配对码：${code.slice(0, 4)} ${code.slice(4)}`,
        "",
        "10 分钟内有效，只能用一次。",
      ].join("\n");
      await context.reply(text, {
        // Otherwise Telegram links it together with the label in front of it.
        entities: [
          { type: "code", offset: text.indexOf(host), length: host.length },
        ],
        reply_markup: new InlineKeyboard().copyText("复制配对码", code),
      });
    });

    this.bot.callbackQuery(/^reject:(.+)$/, async (context) => {
      const rejected = calls.hangUp(context.match[1] ?? "");
      await context.answerCallbackQuery(rejected ? "已拒接" : "来电已结束");
    });

    this.bot.on("message:text", async (context) => {
      const { message_id, message_thread_id, date, text } = context.message;
      const { chat } = context;
      const inGroup = chat.type !== "private";

      if (inGroup && context.entities("bot_command")[0]?.offset === 0) {
        await context.reply("命令请发到和我的私聊里，这条没有当短信发出。", {
          reply_parameters: { message_id },
        });
        return;
      }

      const target = context.message.reply_to_message?.message_id;
      const recipient =
        (target &&
          messages.byTelegramMessage(this.reference(chat.id, target))) ||
        topics.at(chat.id, message_thread_id);

      if (!recipient) {
        await context.reply(
          inGroup
            ? "要发短信，请写在对方的话题里。"
            : "要回短信，请直接回复那条短信通知。",
          {
            reply_markup: this.openButton(chat.id, "写新短信", {
              tab: "messages",
            }),
          },
        );
        return;
      }

      // Telegram repeats an update it got no confirmation for. The same
      // message must then lead to the same SMS.
      const id = Bun.randomUUIDv5(
        `${this.reference(chat.id, message_id)}:${date}`,
        REPLY_IDS,
      );
      this.replies.set(id, {
        chat: chat.id,
        thread: message_thread_id,
        message: message_id,
      });

      try {
        messages.send({
          id,
          phoneId: recipient.phoneId,
          to: recipient.peer,
          body: text,
          sim: recipient.sim,
        });
      } catch (error) {
        this.replies.delete(id);
        if (!(error instanceof AppError)) throw error;
        await context.reply(`⚠️ 没有发出：${error.message}`, {
          reply_parameters: { message_id },
        });
      }
    });

    // A topic looks like any other chat, where a picture would arrive.
    this.bot.on("message:file", async (context) => {
      const { message_id, message_thread_id } = context.message;
      if (topics.at(context.chat.id, message_thread_id))
        await context.reply("⚠️ 没有发出：短信只能发文字", {
          reply_parameters: { message_id },
        });
    });

    this.bot.catch(({ error }) => reportFailure("update")(error));
  }

  /** Tells the owner when the group starts or stops being used. */
  private async checkTopics(id?: number) {
    const before = this.topics.group;
    await this.topics.check(id);
    const { group } = this.topics;
    if (group?.id === before?.id && group?.problem === before?.problem) return;

    await this.say(
      group
        ? this.topicsText()
        : "我已经不在群里了。短信和来电恢复发到这里，不再分话题。",
    );
  }

  private topicsText() {
    const { group } = this.topics;
    const { publicUrl } = this.services.config;
    if (!group)
      return [
        "可以给每个联系人一个话题，短信和通话记录都放在一起：",
        "",
        `1. 在 @BotFather 里给我启用 Main Mini App，地址填 ${publicUrl}`,
        "2. 建一个只有你自己的群，在群的编辑页里打开“话题”",
        "3. 点下面的按钮把我加进去，保留“管理话题”权限",
      ].join("\n");

    const { problem } = group;
    if (!problem)
      return "✅ 短信和来电会发到群里，每个联系人一个话题。在话题里直接写字，就是给对方发短信。\n把我移出群，就恢复发到私聊。";

    const fix = `${TOPIC_PROBLEMS[problem]}${problem === "app" ? ` ${publicUrl}` : ""}`;
    return `⚠️ 还不能按联系人分话题：${fix}。\n改好后发 /topics 让我再看一次。在那之前，短信和来电照旧发到私聊。`;
  }

  /**
   * Message IDs start over in another chat and with another bot, and a reply
   * must never reach whoever had the same number before. The private chat is
   * the one without an ID of its own.
   */
  private reference(chat: number, message: number) {
    return [this.botId, ...(chat === this.owner ? [] : [chat]), message].join(
      ":",
    );
  }

  /** The opposite of `reference`. Null for messages of another bot. */
  private locate(reference: string | null) {
    const [bot, ...ids] = reference?.split(":") ?? [];
    if (bot !== this.botId) return null;
    const [message = 0, chat = this.owner] = ids.map(Number).reverse();
    return { chat, message };
  }

  /**
   * Brings every SMS into the chat, one at a time and oldest first. The
   * database knows what is missing, so nothing is lost in a restart.
   */
  private async announceMessages() {
    if (this.announcing) return;
    this.announcing = true;
    const failed = new Set<string>();

    while (!this.stopped.signal.aborted) {
      const message = this.services.messages
        .unannounced()
        .find(({ id }) => !failed.has(id));
      if (!message) break;

      await this.announceMessage(message).catch((error) => {
        failed.add(message.id);
        reportFailure("message")(error);
      });
    }

    this.announcing = false;
  }

  private async announceMessage(message: Message) {
    const code = extractCode(message.body);
    const buttons = (chat: number) => {
      const keyboard = new InlineKeyboard();
      if (code) keyboard.copyText(`复制 ${code}`, code);
      if (normalizeNumber(message.peer))
        this.addLink(keyboard, chat, "查看会话", {
          phone: message.phoneId,
          peer: message.peer,
        });
      return keyboard;
    };

    const sent = await this.post(
      message,
      messageText(message, this.phoneOf(message)),
      { quiet: Date.now() - message.at > RECENT_MS, buttons },
    );
    this.services.messages.setTelegramMessage(message.id, sent);
  }

  /**
   * Failures always reach the owner. Success shows on the message when it was
   * written in Telegram; otherwise only a topic has use for a record of it.
   */
  private async reportOutgoing(message: Message) {
    if (message.status === "sending") return;

    const reply = this.replies.get(message.id);
    this.replies.delete(message.id);

    if (message.status === "failed") {
      const text = `⚠️ 短信没有发出\n${message.name || message.peer}\n${message.error ?? ""}`;
      if (reply) await this.send(reply, text, { replyTo: reply.message });
      else await this.post(message, text);
    } else if (reply)
      await this.bot.api.setMessageReaction(reply.chat, reply.message, [
        { type: "emoji", emoji: "👍" },
      ]);
    else await this.sendToTopic(message, sentText(message), { quiet: true });
  }

  private queueCall(id: string) {
    this.enqueue(id, "call", () => this.syncCall(id));
  }

  private enqueue(id: string, what: string, run: () => Promise<unknown>) {
    const task = (this.queues.get(id) ?? Promise.resolve())
      .then(async () => void (await run()))
      .catch(reportFailure(what))
      .finally(() => {
        if (this.queues.get(id) === task) this.queues.delete(id);
      });
    this.queues.set(id, task);
  }

  /** Makes the chat message show the call as it is now. */
  private async syncCall(id: string) {
    const { calls, caller } = this.services;
    const shown = this.locate(calls.telegramMessage(id));
    // No need to hear of it twice. Ends early when the call does.
    const quiet = !shown && ((await caller?.rings(id)) ?? false);
    const call = calls.get(id);
    const text = callText(call, this.phoneOf(call));

    if (!shown) {
      // Telegram was unreachable while it rang; only a missed call is still news.
      if (call.phase === "ended" && call.outcome !== "missed") return;
      const sent = await this.post(conversationOf(call), text, {
        quiet,
        buttons: (chat) => this.callKeyboard(chat, call),
      });
      calls.setTelegramMessage(id, sent);
      return;
    }

    try {
      await this.bot.api.editMessageText(shown.chat, shown.message, text, {
        reply_markup: this.callKeyboard(shown.chat, call),
      });
    } catch (error) {
      if (
        !(error instanceof GrammyError && error.description.includes(UNCHANGED))
      )
        throw error;
    }
  }

  private callKeyboard(chat: number, call: Call) {
    const { id, phase, phoneId, number } = call;
    const keyboard = new InlineKeyboard();

    if (phase === "ringing") {
      this.addLink(keyboard, chat, "接听", { call: id });
      keyboard.text("拒接", `${REJECT}${id}`);
    } else if (phase === "active" && call.answeredOn === "app")
      this.addLink(keyboard, chat, "回到通话", { call: id });
    else if (phase === "ended" && normalizeNumber(number)) {
      const again = call.direction === "in" ? "回拨" : "重拨";
      this.addLink(keyboard, chat, again, { phone: phoneId, dial: number });
      this.addLink(keyboard, chat, "发短信", { phone: phoneId, peer: number });
    }

    return keyboard;
  }

  private openButton(
    chat: number,
    text: string,
    query: Record<string, string> = {},
  ) {
    return this.addLink(new InlineKeyboard(), chat, text, query);
  }

  /**
   * Telegram only opens the Mini App straight from a button in the private
   * chat. In a group it takes a link, which has room for a single word.
   */
  private addLink(
    keyboard: InlineKeyboard,
    chat: number,
    text: string,
    query: Record<string, string>,
  ) {
    if (chat === this.owner) return keyboard.webApp(text, this.pageUrl(query));

    const word = Buffer.from(String(new URLSearchParams(query)));
    return keyboard.url(
      text,
      `https://t.me/${this.username}?startapp${word.length > 0 ? `=${word.toString("base64url")}` : ""}`,
    );
  }

  private pageUrl(query: Record<string, string> = {}) {
    const url = new URL("/", this.services.config.publicUrl);
    for (const [name, value] of Object.entries(query))
      url.searchParams.set(name, value);
    return url.toString();
  }

  private phoneOf({ phoneId }: { phoneId: string }) {
    return this.services.phones.list().find(({ id }) => id === phoneId);
  }

  /** What is not about a conversation stays in the private chat. */
  private say(text: string) {
    return this.send({ chat: this.owner }, text);
  }

  /** Better in the private chat than not at all. */
  private async post(
    conversation: Conversation,
    text: string,
    extras: Extras = {},
  ) {
    const sent = await this.sendToTopic(conversation, text, extras).catch(
      (error) => {
        if (!(error instanceof GrammyError)) throw error;
        reportFailure("topic")(error);
        return null;
      },
    );
    return sent ?? this.send({ chat: this.owner }, text, extras);
  }

  /** Null without a group that can be used. */
  private async sendToTopic(
    conversation: Conversation,
    text: string,
    extras: Extras,
  ) {
    await this.ready.promise;
    return this.topics.use(conversation, (topic) =>
      this.send(topic, text, extras),
    );
  }

  /** Returns the reference to the new message. */
  private async send(
    { chat, thread }: Place,
    text: string,
    { quiet, buttons, replyTo }: Extras = {},
  ) {
    const { message_id } = await this.bot.api.sendMessage(chat, text, {
      link_preview_options: { is_disabled: true },
      ...(thread === undefined ? {} : { message_thread_id: thread }),
      ...(quiet === undefined ? {} : { disable_notification: quiet }),
      ...(buttons ? { reply_markup: buttons(chat) } : {}),
      ...(replyTo ? { reply_parameters: { message_id: replyTo } } : {}),
    });
    return this.reference(chat, message_id);
  }
}

const conversationOf = (call: Call): Conversation => ({
  ...call,
  peer: call.number,
});

const reportFailure = (what: string) => (error: unknown) =>
  log("telegram_failed", { what, reason: describe(error) });

/** Telegram's own description is safe; network errors can contain the token. */
const describe = (error: unknown) => {
  if (error instanceof GrammyError)
    return `${error.method} ${error.error_code} ${error.description}`;
  return error instanceof Error ? error.name : "unknown";
};

import type { Trouble } from "@server/caller/protocol";
import type { CallerService } from "@server/caller/service";
import type { CallService } from "@server/calls/service";
import type { Config } from "@server/config";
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
} from "@server/telegram/text";
import type { Call, Message } from "@server/types";
import { AppError } from "@server/utils/errors";
import { log } from "@server/utils/log";
import { normalizeNumber } from "@server/utils/number";
import { Bot, GrammyError, InlineKeyboard } from "grammy";

interface Services {
  config: Config;
  events: Events;
  phones: PhoneService;
  messages: MessageService;
  calls: CallService;
  /** Null without a second account. */
  caller: CallerService | null;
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
/** Any fixed UUID; it only keeps our IDs apart from other uses of UUIDv5. */
const REPLY_IDS = "6f0d8c1e-52a4-4f0b-9a53-0c6e1f7d2b48";

/** The owner's private chat: notifications out, quick actions in. */
export class TelegramBot {
  username = "";
  private readonly bot: Bot;
  private readonly owner: number;
  private readonly stopped = new AbortController();
  private announcing = false;
  /**
   * What concerns one call or phone goes out in order, so that an edit never
   * overtakes the send.
   */
  private readonly queues = new Map<string, Promise<void>>();
  /** SMS sent by replying in the chat, by message ID. */
  private readonly replies = new Map<string, number>();

  constructor(private readonly services: Services) {
    const { config, events } = services;
    this.owner = config.ownerId;
    this.bot = new Bot(config.botToken, {
      client: { apiRoot: config.telegramApiUrl },
    });
    this.bot.api.config.use(persist(this.stopped.signal));

    this.handleUpdates();

    events.on("call", ({ id, direction }) => {
      // Outgoing calls start on screen; the chat has nothing to add.
      if (direction === "in") this.queueCall(id);
    });
    events.on("message", (message) => {
      if (message.direction === "in") void this.announceMessages();
      else this.reportOutgoing(message).catch(reportFailure("message"));
    });
    events.on("phonePaired", (phone) => {
      this.say(
        `✅ 已绑定 ${phone.name}\n这台手机的来电和短信会发到这里。`,
      ).catch(reportFailure("paired"));
    });
    events.on("phoneLost", (phone, awayMs) => {
      this.enqueue(phone.id, "lost", () => this.say(lostText(phone, awayMs)));
    });
    events.on("phoneBack", (phone, awayMs) => {
      this.enqueue(phone.id, "back", () =>
        this.bot.api.sendMessage(this.owner, backText(phone, awayMs), {
          disable_notification: true,
        }),
      );
    });
    events.on("hangupUnconfirmed", (call) => {
      this.say(
        `⚠️ 手机没有确认挂断\n${callerOf(call)}\n请看一下手机，电话可能还没断。`,
      ).catch(reportFailure("hangup"));
    });
    events.on("callerFailed", (call, message) => {
      this.bot.api
        .sendMessage(this.owner, `⚠️ ${message}\n${callerOf(call)}`, {
          reply_markup: this.openButton(
            call.phase === "ringing" ? "打开来电" : "回到通话",
            { call: call.id },
          ),
        })
        .catch(reportFailure("caller"));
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

    this.setUp().catch(reportFailure("setup"));
    // What a restart kept from reaching the chat.
    void this.announceMessages();
    for (const id of this.services.calls.unannounced()) this.queueCall(id);
    await this.bot.start({ allowed_updates: ["message", "callback_query"] });
  }

  async stop() {
    this.stopped.abort();
    await this.bot.stop();
  }

  private async setUp() {
    await this.bot.api.setMyCommands([
      { command: "start", description: "打开面板" },
      { command: "pair", description: "绑定一台安卓手机" },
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

    this.bot.use(async (context, next) => {
      if (context.from?.id === this.owner && context.chat?.type === "private")
        await next();
    });

    this.bot.command("start", async (context) => {
      await context.reply(
        phones.list().length > 0
          ? "新短信和来电会发到这里。回复某条短信，就能直接回信。"
          : "还没有绑定手机，先发送 /pair 绑定一台。",
        { reply_markup: this.openButton("打开") },
      );
    });

    this.bot.command("pair", async (context) => {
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
      const { message_id, date, text } = context.message;
      const target = context.message.reply_to_message?.message_id;
      const original = target
        ? messages.byTelegramMessage(this.reference(target))
        : null;

      if (!original) {
        await context.reply("要回短信，请直接回复那条短信通知。", {
          reply_markup: this.openButton("写新短信", { tab: "messages" }),
        });
        return;
      }

      // Telegram repeats an update it got no confirmation for. The same
      // message must then lead to the same SMS.
      const id = Bun.randomUUIDv5(
        `${this.reference(message_id)}:${date}`,
        REPLY_IDS,
      );
      this.replies.set(id, message_id);

      try {
        messages.send({
          id,
          phoneId: original.phoneId,
          to: original.peer,
          body: text,
          sim: original.sim,
        });
      } catch (error) {
        this.replies.delete(id);
        if (!(error instanceof AppError)) throw error;
        await context.reply(`⚠️ 没有发出：${error.message}`, {
          reply_parameters: { message_id },
        });
      }
    });

    this.bot.catch(({ error }) => reportFailure("update")(error));
  }

  /**
   * Message IDs start over with another bot, and a reply must never reach
   * whoever had the same number before. The token begins with the bot's ID.
   */
  private reference(messageId: number) {
    return `${this.services.config.botToken.split(":")[0]}:${messageId}`;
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
    const keyboard = new InlineKeyboard();
    const code = extractCode(message.body);

    if (code) keyboard.copyText(`复制 ${code}`, code);
    if (normalizeNumber(message.peer))
      keyboard.webApp(
        "查看会话",
        this.pageUrl({ phone: message.phoneId, peer: message.peer }),
      );

    const phone = this.services.phones
      .list()
      .find(({ id }) => id === message.phoneId);
    const sent = await this.bot.api.sendMessage(
      this.owner,
      messageText(message, phone),
      {
        disable_notification: Date.now() - message.at > RECENT_MS,
        link_preview_options: { is_disabled: true },
        reply_markup: keyboard,
      },
    );
    this.services.messages.setTelegramMessage(
      message.id,
      this.reference(sent.message_id),
    );
  }

  /** Failures always reach the chat; success only matters for a chat reply. */
  private async reportOutgoing(message: Message) {
    if (message.status === "sending") return;

    const reply = this.replies.get(message.id);
    this.replies.delete(message.id);

    if (message.status === "failed")
      await this.say(
        `⚠️ 短信没有发出\n${message.name || message.peer}\n${message.error ?? ""}`,
        reply,
      );
    else if (reply)
      await this.bot.api.setMessageReaction(this.owner, reply, [
        { type: "emoji", emoji: "👍" },
      ]);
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
    const { calls, phones, caller } = this.services;
    const shown = calls.telegramMessage(id);
    // No need to hear of it twice. Ends early when the call does.
    const quiet = !shown && ((await caller?.rings(id)) ?? false);
    const call = calls.get(id);
    const messageId = Number(shown?.split(":")[1]);
    const phone = phones.list().find(({ id }) => id === call.phoneId);
    const text = callText(call, phone);
    const keyboard = this.callKeyboard(call);

    if (shown !== this.reference(messageId)) {
      // Telegram was unreachable while it rang; only a missed call is still news.
      if (call.phase === "ended" && call.outcome !== "missed") return;
      const sent = await this.bot.api.sendMessage(this.owner, text, {
        disable_notification: quiet,
        reply_markup: keyboard,
      });
      calls.setTelegramMessage(id, this.reference(sent.message_id));
      return;
    }

    try {
      await this.bot.api.editMessageText(this.owner, messageId, text, {
        reply_markup: keyboard,
      });
    } catch (error) {
      if (
        !(error instanceof GrammyError && error.description.includes(UNCHANGED))
      )
        throw error;
    }
  }

  private callKeyboard(call: Call) {
    const keyboard = new InlineKeyboard();

    if (call.phase === "ringing")
      return keyboard
        .webApp("接听", this.pageUrl({ call: call.id }))
        .text("拒接", `${REJECT}${call.id}`);

    if (call.phase === "active" && call.answeredOn === "app")
      return keyboard.webApp("回到通话", this.pageUrl({ call: call.id }));

    if (call.phase === "ended" && normalizeNumber(call.number))
      return keyboard
        .webApp(
          "回拨",
          this.pageUrl({ phone: call.phoneId, dial: call.number }),
        )
        .webApp(
          "发短信",
          this.pageUrl({ phone: call.phoneId, peer: call.number }),
        );

    return keyboard;
  }

  private openButton(text: string, query: Record<string, string> = {}) {
    return new InlineKeyboard().webApp(text, this.pageUrl(query));
  }

  private pageUrl(query: Record<string, string> = {}) {
    const url = new URL("/", this.services.config.publicUrl);
    for (const [name, value] of Object.entries(query))
      url.searchParams.set(name, value);
    return url.toString();
  }

  private say(text: string, replyTo?: number) {
    return this.bot.api.sendMessage(this.owner, text, {
      ...(replyTo ? { reply_parameters: { message_id: replyTo } } : {}),
    });
  }
}

const reportFailure = (what: string) => (error: unknown) =>
  log("telegram_failed", { what, reason: describe(error) });

/** Telegram's own description is safe; network errors can contain the token. */
const describe = (error: unknown) => {
  if (error instanceof GrammyError)
    return `${error.method} ${error.error_code} ${error.description}`;
  return error instanceof Error ? error.name : "unknown";
};

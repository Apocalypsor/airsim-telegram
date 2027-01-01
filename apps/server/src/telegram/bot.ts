import { randomUUID } from "node:crypto";
import { autoRetry } from "@grammyjs/auto-retry";
import type { CallService } from "@server/calls/service";
import type { Config } from "@server/config";
import type { Events } from "@server/events";
import { extractCode } from "@server/messages/code";
import type { MessageService } from "@server/messages/service";
import type { PhoneService } from "@server/phones/service";
import { callerOf, callText, messageText } from "@server/telegram/text";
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
}

const REJECT = "reject:";
const UNCHANGED = "message is not modified";

/** The owner's private chat: notifications out, quick actions in. */
export class TelegramBot {
  username = "";
  private readonly bot: Bot;
  private readonly owner: number;
  /** Updates of one call run in order, so an edit never overtakes the send. */
  private readonly callQueues = new Map<string, Promise<void>>();
  /** SMS sent by replying in the chat, by message ID. */
  private readonly replies = new Map<string, number>();

  constructor(private readonly services: Services) {
    const { config, events } = services;
    this.owner = config.ownerId;
    this.bot = new Bot(config.botToken, {
      client: { apiRoot: config.telegramApiUrl },
    });
    this.bot.api.config.use(
      autoRetry({ maxRetryAttempts: 5, maxDelaySeconds: 60 }),
    );

    this.handleUpdates();

    events.on("call", (call) => this.queueCall(call));
    events.on("message", (message, silent) => {
      const task =
        message.direction === "in"
          ? this.notifyMessage(message, silent)
          : this.reportOutgoing(message);
      task.catch(reportFailure("message"));
    });
    events.on("phonePaired", (phone) => {
      this.say(
        `✅ 已绑定 ${phone.name}\n这台手机的来电和短信会发到这里。`,
      ).catch(reportFailure("paired"));
    });
    events.on("hangupUnconfirmed", (call) => {
      this.say(
        `⚠️ 手机没有确认挂断\n${callerOf(call)}\n请看一下手机，电话可能还没断。`,
      ).catch(reportFailure("hangup"));
    });
  }

  /** Runs until `stop` is called; rejects when Telegram refuses the bot. */
  async start() {
    await this.bot.init();
    this.username = this.bot.botInfo.username ?? "";
    log("telegram_started", { bot: this.username });

    this.setUp().catch(reportFailure("setup"));
    await this.bot.start({ allowed_updates: ["message", "callback_query"] });
  }

  async stop() {
    await this.bot.stop();
  }

  private async setUp() {
    await this.bot.api.setMyCommands([
      { command: "start", description: "打开电话和短信" },
      { command: "pair", description: "绑定一台安卓手机" },
    ]);
    await this.bot.api.setChatMenuButton({
      chat_id: this.owner,
      menu_button: {
        type: "web_app",
        text: "电话短信",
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
      await context.reply(
        [
          "在安卓手机的 AirSIM Telegram 里点“绑定 Telegram 机器人”，填入：",
          "",
          `服务器地址：${new URL(config.publicUrl).host}`,
          `配对码：${code.slice(0, 4)} ${code.slice(4)}`,
          "",
          "10 分钟内有效，只能用一次。",
        ].join("\n"),
        {
          link_preview_options: { is_disabled: true },
          reply_markup: new InlineKeyboard().copyText("复制配对码", code),
        },
      );
    });

    this.bot.callbackQuery(/^reject:(.+)$/, async (context) => {
      const rejected = calls.hangUp(context.match[1] ?? "");
      await context.answerCallbackQuery(rejected ? "已拒接" : "来电已结束");
    });

    this.bot.on("message:text", async (context) => {
      const target = context.message.reply_to_message?.message_id;
      const original = target ? messages.byTelegramMessage(target) : null;

      if (!original) {
        await context.reply("要回短信，请直接回复那条短信通知。", {
          reply_markup: this.openButton("写新短信", { tab: "messages" }),
        });
        return;
      }

      const id = randomUUID();
      this.replies.set(id, context.message.message_id);

      try {
        messages.send({
          id,
          phoneId: original.phoneId,
          to: original.peer,
          body: context.message.text,
        });
      } catch (error) {
        this.replies.delete(id);
        if (!(error instanceof AppError)) throw error;
        await context.reply(`⚠️ 没有发出：${error.message}`, {
          reply_parameters: { message_id: context.message.message_id },
        });
      }
    });

    this.bot.catch(({ error }) => reportFailure("update")(error));
  }

  private async notifyMessage(message: Message, silent: boolean) {
    const keyboard = new InlineKeyboard();
    const code = extractCode(message.body);

    if (code) keyboard.copyText(`复制 ${code}`, code);
    if (normalizeNumber(message.peer))
      keyboard.webApp(
        "查看会话",
        this.pageUrl({ phone: message.phoneId, peer: message.peer }),
      );

    const sent = await this.bot.api.sendMessage(
      this.owner,
      messageText(message),
      {
        disable_notification: silent,
        link_preview_options: { is_disabled: true },
        reply_markup: keyboard,
      },
    );
    this.services.messages.setTelegramMessage(message.id, sent.message_id);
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

  private queueCall({ id, direction }: Call) {
    // Outgoing calls start on screen; the chat has nothing to add.
    if (direction === "out") return;

    const task = (this.callQueues.get(id) ?? Promise.resolve())
      .then(() => this.syncCall(id))
      .catch(reportFailure("call"))
      .finally(() => {
        if (this.callQueues.get(id) === task) this.callQueues.delete(id);
      });
    this.callQueues.set(id, task);
  }

  /** Makes the chat message show the call as it is now. */
  private async syncCall(id: string) {
    const { calls, phones } = this.services;
    const call = calls.get(id);
    const messageId = calls.telegramMessage(id);
    const phone = phones.list().find(({ id }) => id === call.phoneId);
    const text = callText(call, phone);
    const keyboard = this.callKeyboard(call);

    if (!messageId) {
      // Telegram was unreachable while it rang; only a missed call is still news.
      if (call.phase === "ended" && call.outcome !== "missed") return;
      const sent = await this.bot.api.sendMessage(this.owner, text, {
        reply_markup: keyboard,
      });
      calls.setTelegramMessage(id, sent.message_id);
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

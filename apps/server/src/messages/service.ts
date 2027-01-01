import { randomUUID } from "node:crypto";
import type { AppDatabase } from "@server/db/client";
import {
  type MessageRow,
  messages,
  type PhoneRow,
  phones,
} from "@server/db/schema";
import type { Events } from "@server/events";
import type { CommandQueue, CommandResult } from "@server/phones/commands";
import type { PhoneService } from "@server/phones/service";
import { simLabel } from "@server/phones/telemetry";
import type { Message, Thread } from "@server/types";
import { AppError } from "@server/utils/errors";
import { normalizeNumber, sameNumber } from "@server/utils/number";
import {
  and,
  desc,
  eq,
  getTableColumns,
  isNull,
  lt,
  or,
  sql,
} from "drizzle-orm";

export interface IncomingMessage {
  deliveryId: string;
  sender: string;
  name: string;
  body: string;
  sim: string;
  at: number;
}

export interface OutgoingMessage {
  /** Chosen by the caller; sending the same ID again never sends twice. */
  id: string;
  phoneId: string;
  to: string;
  body: string;
  simId?: string;
}

const PAGE_SIZE = 50;
const SEND_TIMEOUT_MS = 2 * 60_000;
/** An SMS older than this is history being caught up, not news. */
const RECENT_MS = 15 * 60_000;
const UNCONFIRMED = "手机没有确认，短信可能没有发出";

export class MessageService {
  constructor(
    private readonly db: AppDatabase["orm"],
    private readonly phones: PhoneService,
    private readonly commands: CommandQueue,
    private readonly events: Events,
  ) {}

  /** Finishes what a restart interrupted. */
  resume() {
    const interrupted = this.db
      .select()
      .from(messages)
      .where(eq(messages.status, "sending"))
      .all();

    for (const row of interrupted) {
      const phone = this.phones.find(row.phoneId);
      const left = row.at + SEND_TIMEOUT_MS - Date.now();

      if (phone && left > 0) this.transmit(phone, row, left);
      else this.settle(row.id, { status: "expired", error: "" });
    }
  }

  receive(phone: PhoneRow, incoming: IncomingMessage) {
    const row = this.db
      .insert(messages)
      .values({
        id: randomUUID(),
        phoneId: phone.id,
        deliveryId: incoming.deliveryId,
        peer: this.resolvePeer(phone.id, incoming.sender),
        name: incoming.name,
        direction: "in",
        body: incoming.body,
        sim: incoming.sim,
        status: "received",
        unread: true,
        at: incoming.at,
      })
      .onConflictDoNothing()
      .returning()
      .get();

    // The phone retries uploads whose response it never saw.
    if (row)
      this.events.emit(
        "message",
        toMessage(row),
        Date.now() - row.at > RECENT_MS,
      );
  }

  send(outgoing: OutgoingMessage): Message {
    const sent = this.get(outgoing.id);
    if (sent) return toMessage(sent);

    const number = normalizeNumber(outgoing.to);
    if (!number) throw new AppError(422, "INVALID_NUMBER", "号码格式不对");

    const body = outgoing.body.trim();
    if (!body) throw new AppError(422, "EMPTY_MESSAGE", "短信内容不能为空");

    const phone = this.phones.requireOnline(outgoing.phoneId);
    const peer = this.resolvePeer(phone.id, number);
    const latest = this.latest(phone.id, peer);
    const sim = outgoing.simId
      ? phone.sims.find(({ id }) => id === outgoing.simId)
      : phone.sims.find(({ slot }) => simLabel(slot) === latest?.sim);

    if (outgoing.simId && !sim)
      throw new AppError(422, "SIM_NOT_FOUND", "这张 SIM 卡当前不可用");

    const row = this.db
      .insert(messages)
      .values({
        id: outgoing.id,
        phoneId: phone.id,
        peer,
        name: latest?.name ?? "",
        direction: "out",
        body,
        sim: sim ? simLabel(sim.slot) : "",
        simId: sim?.id ?? null,
        status: "sending",
        unread: false,
        at: Date.now(),
      })
      .returning()
      .get();

    this.transmit(phone, row, SEND_TIMEOUT_MS);
    this.events.emit("message", toMessage(row), false);

    return toMessage(row);
  }

  threads(): Thread[] {
    const ranked = this.db
      .select({
        ...getTableColumns(messages),
        rank: sql<number>`row_number() over (
          partition by ${messages.phoneId}, ${messages.peer}
          order by ${messages.at} desc, ${messages.id} desc
        )`.as("rank"),
        unreadCount: sql<number>`sum(${messages.unread}) over (
          partition by ${messages.phoneId}, ${messages.peer}
        )`.as("unread_count"),
      })
      .from(messages)
      .innerJoin(
        phones,
        and(eq(phones.id, messages.phoneId), isNull(phones.removedAt)),
      )
      .as("ranked");

    return this.db
      .select()
      .from(ranked)
      .where(eq(ranked.rank, 1))
      .orderBy(desc(ranked.at))
      .all()
      .map(({ rank: _, unreadCount, ...row }) => ({
        phoneId: row.phoneId,
        peer: row.peer,
        name: row.name,
        unread: unreadCount,
        lastMessage: toMessage(row),
      }));
  }

  /** Newest first. `before` is the ID of the oldest message already shown. */
  page(phoneId: string, peer: string, before?: string): Message[] {
    this.phones.require(phoneId);
    const cursor = before ? this.get(before) : undefined;

    return this.db
      .select()
      .from(messages)
      .where(
        and(
          eq(messages.phoneId, phoneId),
          eq(messages.peer, peer),
          cursor &&
            or(
              lt(messages.at, cursor.at),
              and(eq(messages.at, cursor.at), lt(messages.id, cursor.id)),
            ),
        ),
      )
      .orderBy(desc(messages.at), desc(messages.id))
      .limit(PAGE_SIZE)
      .all()
      .map(toMessage);
  }

  markRead(phoneId: string, peer: string) {
    this.db
      .update(messages)
      .set({ unread: false })
      .where(and(eq(messages.phoneId, phoneId), eq(messages.peer, peer)))
      .run();
  }

  setTelegramMessage(id: string, telegramMessageId: number) {
    this.db
      .update(messages)
      .set({ telegramMessageId })
      .where(eq(messages.id, id))
      .run();
  }

  byTelegramMessage(telegramMessageId: number): Message | null {
    const row = this.db
      .select()
      .from(messages)
      .where(eq(messages.telegramMessageId, telegramMessageId))
      .get();
    return row ? toMessage(row) : null;
  }

  private transmit(phone: PhoneRow, row: MessageRow, lifetimeMs: number) {
    void this.commands
      .run(
        phone,
        row.id,
        {
          type: "send_sms",
          number: row.peer,
          message: row.body,
          ...(row.simId ? { sim_account: row.simId } : {}),
        },
        lifetimeMs,
      )
      .then((result) => this.settle(row.id, result));
  }

  private settle(id: string, result: CommandResult) {
    const row = this.db
      .update(messages)
      .set(
        result.status === "completed"
          ? { status: "sent", error: null }
          : { status: "failed", error: result.error || UNCONFIRMED },
      )
      .where(and(eq(messages.id, id), eq(messages.status, "sending")))
      .returning()
      .get();
    if (row) this.events.emit("message", toMessage(row), false);
  }

  private get(id: string) {
    return this.db.select().from(messages).where(eq(messages.id, id)).get();
  }

  private latest(phoneId: string, peer: string) {
    return this.db
      .select()
      .from(messages)
      .where(
        and(
          eq(messages.phoneId, phoneId),
          eq(messages.peer, peer),
          eq(messages.direction, "in"),
        ),
      )
      .orderBy(desc(messages.at))
      .limit(1)
      .get();
  }

  /** Reuses an existing thread when the number only differs in its prefix. */
  private resolvePeer(phoneId: string, value: string) {
    const peer = normalizeNumber(value) || value.trim();
    const known = this.db
      .selectDistinct({ peer: messages.peer })
      .from(messages)
      .where(eq(messages.phoneId, phoneId))
      .all();

    return known.find((row) => sameNumber(row.peer, peer))?.peer ?? peer;
  }
}

const toMessage = (row: MessageRow): Message => ({
  id: row.id,
  phoneId: row.phoneId,
  peer: row.peer,
  name: row.name,
  direction: row.direction,
  body: row.body,
  sim: row.sim,
  status: row.status,
  error: row.error,
  at: row.at,
});

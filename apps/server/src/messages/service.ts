import { randomUUID } from "node:crypto";
import type { AppDatabase } from "@server/db/client";
import {
  type MessageRow,
  messages,
  type PhoneRow,
  phones,
} from "@server/db/schema";
import type { Events } from "@server/events";
import {
  type CommandQueue,
  type CommandResult,
  PhoneError,
} from "@server/phones/commands";
import type { PhoneService } from "@server/phones/service";
import { simLabel, simNumber } from "@server/phones/telemetry";
import type { Message, Thread } from "@server/types";
import { AppError } from "@server/utils/errors";
import { normalizeNumber, sameNumber } from "@server/utils/number";
import {
  and,
  asc,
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
  /** `SIM 1` or `SIM 2`, used when there is no `simId`. */
  sim?: string;
}

const PAGE_SIZE = 50;
const SEND_TIMEOUT_MS = 2 * 60_000;
const UNCONFIRMED = "手机没有确认，不确定有没有发出";
const UNDELIVERED = "手机一直不在线，没有发出";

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

      if (phone && left > 0) this.transmit(phone, row, left, true);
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
        simNumber: simNumber(phone.sims, incoming.sim),
        status: "received",
        unread: true,
        at: incoming.at,
      })
      .onConflictDoNothing()
      .returning()
      .get();

    // The phone retries uploads whose response it never saw.
    if (row) this.events.emit("message", toMessage(row));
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
    const label = outgoing.sim || latest?.sim;
    const sim = outgoing.simId
      ? phone.sims.find(({ id }) => id === outgoing.simId)
      : phone.sims.find(({ slot }) => simLabel(slot) === label);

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
        simNumber: sim ? sim.number : simNumber(phone.sims, ""),
        simId: sim?.id ?? null,
        status: "sending",
        unread: false,
        at: Date.now(),
      })
      .returning()
      .get();

    this.transmit(phone, row, SEND_TIMEOUT_MS);
    this.events.emit("message", toMessage(row));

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

  /** Received SMS the chat does not show yet, oldest first. */
  unannounced(): Message[] {
    return this.db
      .select()
      .from(messages)
      .where(
        and(eq(messages.direction, "in"), isNull(messages.telegramMessage)),
      )
      .orderBy(asc(messages.at), asc(messages.id))
      .limit(PAGE_SIZE)
      .all()
      .map(toMessage);
  }

  setTelegramMessage(id: string, telegramMessage: string) {
    this.db
      .update(messages)
      .set({ telegramMessage })
      .where(eq(messages.id, id))
      .run();
  }

  byTelegramMessage(telegramMessage: string): Message | null {
    const row = this.db
      .select()
      .from(messages)
      .where(eq(messages.telegramMessage, telegramMessage))
      .get();
    return row ? toMessage(row) : null;
  }

  private transmit(
    phone: PhoneRow,
    row: MessageRow,
    lifetimeMs: number,
    repeated = false,
  ) {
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
        repeated,
      )
      .then((result) => this.settle(row.id, result));
  }

  private settle(id: string, result: CommandResult) {
    const row = this.db
      .update(messages)
      .set(
        result.status === "completed"
          ? { status: "sent", error: null }
          : { status: "failed", error: describeFailure(result) },
      )
      .where(and(eq(messages.id, id), eq(messages.status, "sending")))
      .returning()
      .get();
    if (row) this.events.emit("message", toMessage(row));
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

    if (known.some((row) => row.peer === peer)) return peer;
    const similar = known.filter((row) => sameNumber(row.peer, peer));
    // With two candidates there is no telling whom the short form means.
    return similar.length === 1 && similar[0] ? similar[0].peer : peer;
  }
}

const describeFailure = ({ status, error }: CommandResult) => {
  if (status === "undelivered") return UNDELIVERED;
  if (!error || error === PhoneError.resultUnknown) return UNCONFIRMED;
  return error;
};

const toMessage = (row: MessageRow): Message => ({
  id: row.id,
  phoneId: row.phoneId,
  peer: row.peer,
  name: row.name,
  direction: row.direction,
  body: row.body,
  sim: row.sim,
  simNumber: row.simNumber,
  status: row.status,
  error: row.error,
  at: row.at,
});

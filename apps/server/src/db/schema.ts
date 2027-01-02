import type { Battery, CallOutcome, CallPhase, Sim } from "@server/types";
import {
  index,
  integer,
  primaryKey,
  sqliteTable,
  text,
  uniqueIndex,
} from "drizzle-orm/sqlite-core";

export const phones = sqliteTable("phones", {
  id: text("id").primaryKey(),
  /** Stable per Android installation, so pairing again keeps the history. */
  agentId: text("agent_id").notNull().unique(),
  secretHash: text("secret_hash").notNull(),
  name: text("name").notNull(),
  model: text("model").notNull(),
  battery: text("battery", { mode: "json" }).$type<Battery>(),
  sims: text("sims", { mode: "json" }).$type<Sim[]>().notNull(),
  lastSeenAt: integer("last_seen_at"),
  /** The last contact before the owner was told that it is gone. */
  lostSince: integer("lost_since"),
  pairedAt: integer("paired_at").notNull(),
  /** Set when unbound. The row stays so that binding again restores history. */
  removedAt: integer("removed_at"),
});

export const messages = sqliteTable(
  "messages",
  {
    id: text("id").primaryKey(),
    phoneId: text("phone_id")
      .notNull()
      .references(() => phones.id),
    /** The phone's ID of a received SMS; uploads are retried with the same one. */
    deliveryId: text("delivery_id"),
    peer: text("peer").notNull(),
    name: text("name").notNull(),
    direction: text("direction").$type<"in" | "out">().notNull(),
    body: text("body").notNull(),
    sim: text("sim").notNull(),
    /** Kept with the record, because another card can take over the slot. */
    simNumber: text("sim_number").notNull().default(""),
    simId: text("sim_id"),
    status: text("status")
      .$type<"received" | "sending" | "sent" | "failed">()
      .notNull(),
    error: text("error"),
    unread: integer("unread", { mode: "boolean" }).notNull(),
    at: integer("at").notNull(),
    /**
     * Where Telegram shows it: `<bot ID>:<message ID>` in the private chat,
     * `<bot ID>:<group ID>:<message ID>` in a group.
     */
    telegramMessage: text("telegram_message"),
  },
  (table) => [
    uniqueIndex("messages_delivery").on(table.phoneId, table.deliveryId),
    index("messages_thread").on(table.phoneId, table.peer, table.at),
    index("messages_telegram").on(table.telegramMessage),
  ],
);

export const calls = sqliteTable(
  "calls",
  {
    id: text("id").primaryKey(),
    phoneId: text("phone_id")
      .notNull()
      .references(() => phones.id),
    /** The phone's own name for the call; every command must repeat it. */
    agentCallId: text("agent_call_id").notNull(),
    generation: integer("generation").notNull(),
    secretHash: text("secret_hash").notNull(),
    direction: text("direction").$type<"in" | "out">().notNull(),
    number: text("number").notNull(),
    name: text("name").notNull(),
    sim: text("sim").notNull(),
    simNumber: text("sim_number").notNull().default(""),
    phase: text("phase").$type<CallPhase>().notNull(),
    answeredOn: text("answered_on").$type<"app" | "phone">(),
    outcome: text("outcome").$type<CallOutcome>(),
    error: text("error"),
    at: integer("at").notNull(),
    answeredAt: integer("answered_at"),
    endedAt: integer("ended_at"),
    /**
     * What the phone was asked to do with the call and has not confirmed. It
     * must survive a restart, or nobody would hang the call up.
     */
    unconfirmed: text("unconfirmed").$type<"answer" | "reject" | "end">(),
    telegramMessage: text("telegram_message"),
  },
  (table) => [index("calls_at").on(table.at)],
);

/** The Telegram group with a topic for every conversation; at most one. */
export const groups = sqliteTable("groups", {
  id: integer("id").primaryKey(),
});

/** Rows of an earlier group stay, in case the owner goes back to it. */
export const topics = sqliteTable(
  "topics",
  {
    groupId: integer("group_id").notNull(),
    threadId: integer("thread_id").notNull(),
    phoneId: text("phone_id")
      .notNull()
      .references(() => phones.id),
    peer: text("peer").notNull(),
    /** Contact name on the phone, or an empty string. */
    name: text("name").notNull().default(""),
    title: text("title").notNull(),
    /** The SIM the conversation last went through; SMS written here use it. */
    sim: text("sim").notNull(),
  },
  (table) => [
    primaryKey({ columns: [table.groupId, table.threadId] }),
    uniqueIndex("topics_conversation").on(
      table.groupId,
      table.phoneId,
      table.peer,
    ),
  ],
);

export type PhoneRow = typeof phones.$inferSelect;
export type MessageRow = typeof messages.$inferSelect;
export type CallRow = typeof calls.$inferSelect;
export type TopicRow = typeof topics.$inferSelect;

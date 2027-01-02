import { randomUUID } from "node:crypto";
import type { AppDatabase } from "@server/db/client";
import { type PhoneRow, phones } from "@server/db/schema";
import type { Events } from "@server/events";
import type { CommandQueue } from "@server/phones/commands";
import { PairingCodes } from "@server/phones/pairing";
import { parseBattery, parseSims } from "@server/phones/telemetry";
import type { Phone } from "@server/types";
import { AppError } from "@server/utils/errors";
import { log, tag } from "@server/utils/log";
import { hashSecret, randomToken, secretMatches } from "@server/utils/secrets";
import { and, asc, eq, isNull } from "drizzle-orm";

interface PairingClaim {
  code: string;
  agentId: string;
  name: string;
  model: string;
}

export const defaultPresence = {
  checkMs: 10_000,
  /** The phone sends a heartbeat every 120 s, plus some slack. */
  onlineMs: 150_000,
  /** A sleeping phone can take six minutes to notice a broken connection. */
  lostMs: 10 * 60_000,
};

export class PhoneService {
  readonly codes = new PairingCodes();
  /** Last presence sent to clients, so that only changes are broadcast. */
  private readonly presence = new Map<string, boolean>();
  private readonly timer: Timer;
  private readonly startedAt = performance.now();

  constructor(
    private readonly db: AppDatabase["orm"],
    private readonly commands: CommandQueue,
    private readonly events: Events,
    private readonly timing = defaultPresence,
  ) {
    this.timer = setInterval(() => this.checkPresence(), timing.checkMs);
    this.timer.unref();
  }

  stop() {
    clearInterval(this.timer);
  }

  list(): Phone[] {
    return this.rows().map((row) => this.toPhone(row));
  }

  /** The bound phone, or a 404 the page can show. */
  require(id: string): PhoneRow {
    const row = this.find(id);
    if (!row) throw new AppError(404, "PHONE_NOT_FOUND", "这台手机已解除绑定");
    return row;
  }

  requireOnline(id: string): PhoneRow {
    const row = this.require(id);
    if (!this.isOnline(row))
      throw new AppError(409, "PHONE_OFFLINE", "手机不在线，请检查网络和 App");
    return row;
  }

  authenticate(id: string, secret: string): PhoneRow | null {
    const row = this.find(id);
    return row && secretMatches(secret, row.secretHash) ? row : null;
  }

  pair(claim: PairingClaim) {
    this.codes.redeem(claim.code);

    const secret = randomToken();
    const values = {
      secretHash: hashSecret(secret),
      name: claim.name,
      model: claim.model,
      lastSeenAt: Date.now(),
      lostSince: null,
      pairedAt: Date.now(),
      removedAt: null,
    };
    const row = this.db
      .insert(phones)
      .values({
        id: randomUUID(),
        agentId: claim.agentId,
        battery: null,
        sims: [],
        ...values,
      })
      .onConflictDoUpdate({ target: phones.agentId, set: values })
      .returning()
      .get();

    // A socket opened with the previous secret must not survive.
    this.commands.forget(row.id);
    log("phone_paired", { phone: tag(row.id) });
    this.broadcast(row);
    this.events.emit("phonePaired", this.toPhone(row));

    return { id: row.id, secret };
  }

  remove(id: string) {
    const row = this.require(id);
    this.db
      .update(phones)
      .set({ removedAt: Date.now(), secretHash: "" })
      .where(eq(phones.id, row.id))
      .run();
    this.commands.forget(row.id);
    this.presence.delete(row.id);
    log("phone_removed", { phone: tag(row.id) });
    this.events.emit("phoneRemoved", row.id);
  }

  heartbeat(row: PhoneRow, body: Record<string, unknown>) {
    const updated = this.db
      .update(phones)
      .set({
        name: text(body.device_name) || row.name,
        model: text(body.model) || row.model,
        battery: parseBattery(body.battery),
        sims: parseSims(body.sim_slots),
        lastSeenAt: Date.now(),
      })
      .where(eq(phones.id, row.id))
      .returning()
      .get();
    this.broadcast(updated);
  }

  /** Any authenticated contact proves that the phone is reachable. */
  touch(row: PhoneRow) {
    this.db
      .update(phones)
      .set({ lastSeenAt: Date.now() })
      .where(eq(phones.id, row.id))
      .run();
    this.checkPresence();
  }

  find(id: string) {
    return this.db
      .select()
      .from(phones)
      .where(and(eq(phones.id, id), isNull(phones.removedAt)))
      .get();
  }

  private rows() {
    return this.db
      .select()
      .from(phones)
      .where(isNull(phones.removedAt))
      .orderBy(asc(phones.name))
      .all();
  }

  private isOnline(row: PhoneRow) {
    return (
      this.commands.isConnected(row.id) ||
      Date.now() - (row.lastSeenAt ?? 0) < this.timing.onlineMs
    );
  }

  private checkPresence() {
    for (const row of this.rows()) {
      const online = this.isOnline(row);
      if (this.presence.get(row.id) !== online) this.broadcast(row);

      if (online && row.lostSince !== null) {
        this.setLostSince(row.id, null);
        this.events.emit(
          "phoneBack",
          this.toPhone(row),
          Date.now() - row.lostSince,
        );
      } else if (!online && row.lostSince === null) {
        const seenAt = row.lastSeenAt ?? row.pairedAt;
        const awayMs = Date.now() - seenAt;
        // While the server itself was down, no phone could reach it.
        const upMs = performance.now() - this.startedAt;
        if (Math.min(awayMs, upMs) < this.timing.lostMs) continue;
        this.setLostSince(row.id, seenAt);
        this.events.emit("phoneLost", this.toPhone(row), awayMs);
      }
    }
  }

  private setLostSince(id: string, lostSince: number | null) {
    this.db.update(phones).set({ lostSince }).where(eq(phones.id, id)).run();
  }

  private broadcast(row: PhoneRow) {
    const phone = this.toPhone(row);
    this.presence.set(row.id, phone.online);
    this.events.emit("phone", phone);
  }

  private toPhone(row: PhoneRow): Phone {
    return {
      id: row.id,
      name: row.name,
      model: row.model,
      online: this.isOnline(row),
      lastSeenAt: row.lastSeenAt,
      pairedAt: row.pairedAt,
      battery: row.battery,
      sims: row.sims,
    };
  }
}

const text = (value: unknown) =>
  typeof value === "string" ? value.trim().slice(0, 100) : "";

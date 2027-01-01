import { randomUUID } from "node:crypto";
import type { AgentMedia, AppClient, CallSession } from "@server/calls/session";
import type { AppDatabase } from "@server/db/client";
import { type CallRow, calls, type PhoneRow, phones } from "@server/db/schema";
import type { Events } from "@server/events";
import type { CallIdentity, CommandQueue } from "@server/phones/commands";
import type { PhoneService } from "@server/phones/service";
import { simLabel } from "@server/phones/telemetry";
import {
  AUDIO_FRAME_BYTES,
  type Call,
  type CallOutcome,
  type MediaState,
} from "@server/types";
import { AppError } from "@server/utils/errors";
import { log, tag } from "@server/utils/log";
import { normalizeNumber } from "@server/utils/number";
import { hashSecret, randomToken, secretMatches } from "@server/utils/secrets";
import { and, desc, eq, getTableColumns, isNull, lt, ne } from "drizzle-orm";

export interface IncomingCall {
  id: string;
  agentCallId: string;
  generation: number;
  secret: string;
  number: string;
  name: string;
  sim: string;
}

export interface CallTiming {
  /** How long a controlled call may be without a page before it is ended. */
  clientGraceMs: number;
  /** How long the phone's audio connection may be gone during a call. */
  agentGraceMs: number;
  dialLifetimeMs: number;
  answerRetryMs: number;
  answerDeadlineMs: number;
  hangupRetryMs: number;
  /** How long a hang-up waits for a phone that is offline. */
  hangupLifetimeMs: number;
  hangupAttempts: number;
}

export const defaultTiming: CallTiming = {
  clientGraceMs: 20_000,
  agentGraceMs: 90_000,
  dialLifetimeMs: 30_000,
  answerRetryMs: 1_000,
  answerDeadlineMs: 15_000,
  hangupRetryMs: 1_500,
  hangupLifetimeMs: 5 * 60_000,
  hangupAttempts: 6,
};

/** The phone's answer when it does not know the call it should act on. */
const NO_CALL = "call_mismatch";
const PAGE_SIZE = 50;
const MAX_FRAMES_PER_PACKET = 10;

/**
 * Owns the life of every call: what the phone reports, what the Mini App asks
 * for, and the audio between them.
 */
export class CallService {
  private readonly sessions = new Map<string, CallSession>();

  constructor(
    private readonly db: AppDatabase["orm"],
    private readonly phones: PhoneService,
    private readonly commands: CommandQueue,
    private readonly events: Events,
    private readonly publicUrl: string,
    private readonly timing: CallTiming = defaultTiming,
  ) {}

  /** Picks up calls that were in progress when the server restarted. */
  resume() {
    const live = this.db
      .select()
      .from(calls)
      .where(ne(calls.phase, "ended"))
      .all();

    for (const call of live) {
      const session = this.open(call, call.answeredOn === "app");
      this.watchAgent(session);
      this.watchClient(session);
    }
  }

  /** Keeps the calls in the database; `resume` continues with them. */
  stop() {
    for (const session of this.sessions.values()) clearTimers(session);
    this.sessions.clear();
  }

  // Reports from the phone

  incoming(phone: PhoneRow, incoming: IncomingCall) {
    // Retried uploads carry the same ID.
    if (this.row(incoming.id)) return;

    const call = this.db
      .insert(calls)
      .values({
        id: incoming.id,
        phoneId: phone.id,
        agentCallId: incoming.agentCallId,
        generation: incoming.generation,
        secretHash: hashSecret(incoming.secret),
        direction: "in",
        number: incoming.number,
        name: incoming.name,
        sim: incoming.sim,
        phase: "ringing",
        at: Date.now(),
      })
      .returning()
      .get();

    this.watchAgent(this.open(call, false));
    log("call_incoming", { call: tag(call.id), phone: tag(phone.id) });
    this.events.emit("call", toCall(call));
  }

  /** Applies a phase reported by the phone. Returns false for unknown calls. */
  report(phone: PhoneRow, id: string, phase: string) {
    const call = this.row(id);
    if (!call || call.phoneId !== phone.id) return false;

    const session = this.sessions.get(id);
    if (!session) return true;

    if (phase === "active") this.activate(session);

    if (phase === "ended") {
      session.endedByPhone = true;
      this.finish(session, this.outcomeOf(session));
      this.release(session);
    }

    return true;
  }

  /** Checks a phone that wants to open the audio connection of a call. */
  authorizeAgent(id: string, secret: string): 200 | 401 | 404 | 410 {
    const call = this.row(id);
    if (!call) return 404;
    if (!secretMatches(secret, call.secretHash)) return 401;
    return this.sessions.has(id) && call.phase !== "ended" ? 200 : 410;
  }

  attachAgent(id: string, agent: AgentMedia) {
    const session = this.sessions.get(id);
    if (!session) return agent.close(4004, "call ended");

    session.agent?.close(4001, "replaced by a newer connection");
    session.agent = agent;
    session.answered = false;
    clearTimeout(session.agentGrace);
    this.sendAnswer(session);
  }

  detachAgent(id: string, agent: AgentMedia) {
    const session = this.sessions.get(id);
    if (session?.agent !== agent) return;

    session.agent = null;
    session.answered = false;
    clearTimeout(session.answerRetry);
    this.setMedia(session, "waiting");
    this.watchAgent(session);
  }

  agentStatus(id: string, status: string, message: string) {
    const session = this.sessions.get(id);
    if (!session) return;

    switch (status) {
      case "answer_ok":
        this.acknowledgeAnswer(session);
        break;
      case "active":
        this.acknowledgeAnswer(session);
        this.activate(session);
        break;
      case "answer_unavailable":
        this.refuseAnswer(session, "手机的通话声音通道没有就绪，没有接听");
        break;
      case "action_error":
        log("call_agent_error", { call: tag(id), reason: reasonCode(message) });
        break;
    }
  }

  agentAudio(id: string, frame: Uint8Array) {
    const session = this.sessions.get(id);
    if (!session?.client || !isAudio(frame)) return;

    this.setMedia(session, session.call.phase === "active" ? "live" : "early");
    session.client.sendAudio(frame);
  }

  // Requests from the Mini App

  dial(request: {
    id: string;
    phoneId: string;
    number: string;
    simId?: string;
  }) {
    const existing = this.row(request.id);
    if (existing) return toCall(existing);

    const number = normalizeNumber(request.number);
    if (!number) throw new AppError(422, "INVALID_NUMBER", "号码格式不对");

    const phone = this.phones.requireOnline(request.phoneId);
    if (this.isBusy(phone.id))
      throw new AppError(409, "PHONE_BUSY", "这台手机正在通话");

    const sim = phone.sims.find(({ id }) => id === request.simId);
    if (request.simId && !sim)
      throw new AppError(422, "SIM_NOT_FOUND", "这张 SIM 卡当前不可用");

    const secret = randomToken();
    const call = this.db
      .insert(calls)
      .values({
        id: request.id,
        phoneId: phone.id,
        agentCallId: `outgoing-${request.id}`,
        generation: 1,
        secretHash: hashSecret(secret),
        direction: "out",
        number,
        name: "",
        sim: sim ? simLabel(sim.slot) : "",
        phase: "dialing",
        answeredOn: "app",
        at: Date.now(),
      })
      .returning()
      .get();

    const session = this.open(call, true);
    this.watchAgent(session);
    this.watchClient(session);
    log("call_dialing", { call: tag(call.id), phone: tag(phone.id) });
    this.events.emit("call", toCall(call));

    void this.commands
      .run(
        phone,
        call.id,
        {
          type: "dial",
          number,
          ...(sim ? { sim_account: sim.id } : {}),
          call: {
            ...identity(call),
            call_secret: secret,
            relay_url: this.publicUrl,
            direction: "outgoing",
            media_transport: "legacy_pcm",
          },
        },
        this.timing.dialLifetimeMs,
      )
      .then(({ status, error }) => {
        if (status === "completed" || session.call.phase === "ended") return;

        if (status === "failed") {
          session.endedByPhone = true;
          this.finish(session, "failed", error || "手机没能拨出这个号码");
          this.release(session);
        } else {
          // The phone may have dialled without being able to say so.
          this.finish(session, "failed", "手机没有响应");
          void this.hangUpOnPhone(session);
        }
      });

    return toCall(call);
  }

  join(client: AppClient, id: string) {
    const session = this.sessions.get(id);
    if (!session?.controlled || session.call.phase === "ended")
      return fail(client, id, "通话已结束");

    this.attachClient(session, client);
  }

  answer(client: AppClient, id: string) {
    const session = this.sessions.get(id);

    if (!session || session.call.phase === "ended")
      return fail(client, id, "来电已结束");
    if (session.controlled) return this.attachClient(session, client);
    if (session.call.phase === "active")
      return fail(client, id, "已在手机上接听");

    session.controlled = true;
    this.attachClient(session, client);
    session.answerDeadline = setTimeout(
      () => this.refuseAnswer(session, "手机没有响应，没有接听"),
      this.timing.answerDeadlineMs,
    );
    this.sendAnswer(session);
  }

  /** Rejects a ringing call or ends the current one. */
  hangUp(id: string) {
    const session = this.sessions.get(id);
    if (!session || session.call.phase === "ended") return false;
    // Somebody is talking on the phone itself.
    if (session.call.phase === "active" && !session.controlled) return false;

    if (session.call.phase === "ringing") session.rejected = true;
    // A dial that was not delivered yet must not go out after the user gave up.
    this.commands.cancel(session.call.phoneId, session.call.id);
    this.finish(session, this.outcomeOf(session));
    void this.hangUpOnPhone(session);

    return true;
  }

  dtmf(client: AppClient, id: string, digit: string) {
    const session = this.sessions.get(id);
    if (!session?.controlled || session.call.phase !== "active") return;
    if (!/^[0-9*#]$/.test(digit)) return;

    const phone = this.phones.find(session.call.phoneId);
    if (!phone) return;

    void this.commands
      .run(
        phone,
        randomUUID(),
        { type: "dtmf", number: digit, call: identity(session.call) },
        5_000,
      )
      .then(({ status }) => {
        if (status !== "completed") fail(client, id, "按键没有发送成功");
      });
  }

  clientAudio(client: AppClient, frame: Uint8Array) {
    const session = this.sessionOf(client);
    if (session?.answered && isAudio(frame)) session.agent?.send(frame);
  }

  detachClient(client: AppClient) {
    const session = this.sessionOf(client);
    if (!session) return;
    session.client = null;
    this.watchClient(session);
  }

  // Reads

  get(id: string): Call {
    const call = this.row(id);
    if (!call) throw new AppError(404, "CALL_NOT_FOUND", "找不到这通电话");
    return toCall(call);
  }

  /** Newest first. `before` is the ID of the oldest call already shown. */
  page(before?: string): Call[] {
    const cursor = before ? this.row(before) : undefined;

    return this.db
      .select(getTableColumns(calls))
      .from(calls)
      .innerJoin(
        phones,
        and(eq(phones.id, calls.phoneId), isNull(phones.removedAt)),
      )
      .where(cursor && lt(calls.at, cursor.at))
      .orderBy(desc(calls.at))
      .limit(PAGE_SIZE)
      .all()
      .map(toCall);
  }

  telegramMessage(id: string) {
    return this.row(id)?.telegramMessageId ?? null;
  }

  setTelegramMessage(id: string, telegramMessageId: number) {
    this.db
      .update(calls)
      .set({ telegramMessageId })
      .where(eq(calls.id, id))
      .run();
  }

  // Internals

  private open(call: CallRow, controlled: boolean) {
    const session: CallSession = {
      call,
      agent: null,
      client: null,
      media: "waiting",
      controlled,
      answerId: randomUUID(),
      answered: false,
      rejected: false,
      hangingUp: false,
      endedByPhone: false,
    };
    this.sessions.set(call.id, session);
    return session;
  }

  /** Forgets the call once neither side has anything left to do. */
  private release(session: CallSession) {
    clearTimers(session);
    this.sessions.delete(session.call.id);
    session.agent?.close(1000, "call ended");
    session.agent = null;
    session.client = null;
  }

  private activate(session: CallSession) {
    if (session.call.phase === "active" || session.call.phase === "ended")
      return;

    clearTimeout(session.answerDeadline);
    this.update(session, {
      phase: "active",
      answeredOn: session.controlled ? "app" : "phone",
      answeredAt: Date.now(),
    });
    log("call_active", {
      call: tag(session.call.id),
      on: session.call.answeredOn,
    });
  }

  private finish(
    session: CallSession,
    outcome: CallOutcome,
    error: string | null = null,
  ) {
    if (session.call.phase === "ended") return;

    clearTimeout(session.answerRetry);
    clearTimeout(session.answerDeadline);
    this.update(session, {
      phase: "ended",
      outcome,
      error,
      endedAt: Date.now(),
    });
    // The phone may keep streaming until it has confirmed the hang-up.
    session.client = null;
    log("call_ended", { call: tag(session.call.id), outcome });
  }

  private update(session: CallSession, patch: Partial<CallRow>) {
    session.call = this.db
      .update(calls)
      .set(patch)
      .where(eq(calls.id, session.call.id))
      .returning()
      .get();
    this.events.emit("call", toCall(session.call));
  }

  private outcomeOf({ call, rejected }: CallSession): CallOutcome {
    if (call.phase === "active") return "completed";
    if (call.direction === "out") return "unanswered";
    return rejected ? "rejected" : "missed";
  }

  /**
   * Asks the phone to pick up, or for an outgoing call to open its audio. The
   * phone answers `call_not_ready` while it is still setting the call up, and a
   * new audio connection always has to be told again.
   */
  private sendAnswer(session: CallSession) {
    if (!session.controlled || !session.agent || session.answered) return;
    if (session.call.phase === "ended") return;

    clearTimeout(session.answerRetry);
    session.agent.send(
      JSON.stringify({
        action: "answer",
        ...identity(session.call),
        command_id: session.answerId,
        trace_id: `telegram-${session.answerId}`,
        early_media_version: 1,
      }),
    );
    session.answerRetry = setTimeout(
      () => this.sendAnswer(session),
      this.timing.answerRetryMs,
    );
  }

  private acknowledgeAnswer(session: CallSession) {
    session.answered = true;
    clearTimeout(session.answerRetry);
    clearTimeout(session.answerDeadline);
  }

  /** Nothing was picked up: the phone keeps ringing and can be tried again. */
  private refuseAnswer(session: CallSession, message: string) {
    if (session.call.phase !== "ringing" || !session.controlled) return;

    clearTimeout(session.answerRetry);
    clearTimeout(session.answerDeadline);
    session.controlled = false;
    session.answerId = randomUUID();
    if (session.client) fail(session.client, session.call.id, message);
    session.client = null;
    log("call_answer_refused", { call: tag(session.call.id) });
  }

  private attachClient(session: CallSession, client: AppClient) {
    clearTimeout(session.clientGrace);
    if (session.client && session.client !== client)
      session.client.send({ type: "call.taken", id: session.call.id });
    session.client = client;
    client.send({
      type: "call.media",
      id: session.call.id,
      state: session.media,
    });
  }

  private setMedia(session: CallSession, state: MediaState) {
    if (session.media === state) return;
    session.media = state;
    session.client?.send({ type: "call.media", id: session.call.id, state });
  }

  /** Nobody may be left in a call that no page controls. */
  private watchClient(session: CallSession) {
    if (!session.controlled || session.call.phase === "ended") return;
    clearTimeout(session.clientGrace);
    session.clientGrace = setTimeout(() => {
      log("call_abandoned", { call: tag(session.call.id) });
      this.hangUp(session.call.id);
    }, this.timing.clientGraceMs);
  }

  private watchAgent(session: CallSession) {
    clearTimeout(session.agentGrace);
    session.agentGrace = setTimeout(() => {
      if (session.call.phase === "ended") return;
      this.finish(
        session,
        session.call.phase === "ringing" ? "missed" : "lost",
      );
      // A call answered on the phone itself is none of our business.
      if (session.controlled) void this.hangUpOnPhone(session);
      else this.release(session);
    }, this.timing.agentGraceMs);
  }

  /** Repeats the hang-up until the phone confirms that the call is over. */
  private async hangUpOnPhone(session: CallSession) {
    if (session.hangingUp) return;
    session.hangingUp = true;

    const action = session.rejected ? "reject" : "end";

    for (let attempt = 1; attempt <= this.timing.hangupAttempts; attempt++) {
      const phone = this.phones.find(session.call.phoneId);
      if (!phone || session.endedByPhone) break;

      const { status, error } = await this.commands.run(
        phone,
        randomUUID(),
        { type: "call_control", action, call: identity(session.call) },
        this.timing.hangupLifetimeMs,
      );
      if (status === "expired") break;
      if (status === "failed" && attempt < this.timing.hangupAttempts)
        await Bun.sleep(this.timing.hangupRetryMs);
      // "No such call" can also mean that the phone is still placing it, so it
      // only counts once the phone keeps saying so.
      else session.endedByPhone = status === "completed" || error === NO_CALL;
    }

    if (!session.endedByPhone && this.phones.find(session.call.phoneId)) {
      log("call_hangup_unconfirmed", { call: tag(session.call.id) });
      this.events.emit("hangupUnconfirmed", toCall(session.call));
    }

    this.release(session);
  }

  private isBusy(phoneId: string) {
    return [...this.sessions.values()].some(
      ({ call }) => call.phoneId === phoneId,
    );
  }

  private sessionOf(client: AppClient) {
    for (const session of this.sessions.values())
      if (session.client === client) return session;
  }

  private row(id: string) {
    return this.db.select().from(calls).where(eq(calls.id, id)).get();
  }
}

const clearTimers = (session: CallSession) => {
  clearTimeout(session.answerRetry);
  clearTimeout(session.answerDeadline);
  clearTimeout(session.clientGrace);
  clearTimeout(session.agentGrace);
};

const identity = (call: CallRow): CallIdentity => ({
  call_id: call.agentCallId,
  call_uuid: call.id,
  generation: call.generation,
});

const fail = (client: AppClient, id: string, message: string) =>
  client.send({ type: "call.error", id, message });

const isAudio = (frame: Uint8Array) =>
  frame.byteLength > 0 &&
  frame.byteLength % AUDIO_FRAME_BYTES === 0 &&
  frame.byteLength <= AUDIO_FRAME_BYTES * MAX_FRAMES_PER_PACKET;

/** The phone's text may contain anything; only its machine code is logged. */
const reasonCode = (message: string) =>
  /^[a-z_]{1,40}$/.test(message) ? message : "other";

const toCall = (row: CallRow): Call => ({
  id: row.id,
  phoneId: row.phoneId,
  direction: row.direction,
  number: row.number,
  name: row.name,
  sim: row.sim,
  phase: row.phase,
  answeredOn: row.answeredOn,
  outcome: row.outcome,
  error: row.error,
  at: row.at,
  answeredAt: row.answeredAt,
  endedAt: row.endedAt,
});

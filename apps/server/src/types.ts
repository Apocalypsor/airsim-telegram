/** Shapes shared with the Mini App. Everything here crosses the network as JSON. */

export interface Sim {
  /** Opaque handle the phone uses to select this SIM. */
  id: string;
  /** Zero-based slot, or -1 when the phone does not report one. */
  slot: number;
  label: string;
  /**
   * What the owner calls it, or an empty string. Older apps leave it out and
   * only put that name in `label` and `carrier`.
   */
  customName?: string;
  number: string;
  carrier: string;
  /** 0 to 4 bars. */
  signal: number | null;
  defaultVoice: boolean;
  defaultSms: boolean;
}

export interface Battery {
  percent: number;
  charging: boolean;
}

export interface Phone {
  id: string;
  name: string;
  model: string;
  online: boolean;
  lastSeenAt: number | null;
  /** Changes when the phone is bound again. */
  pairedAt: number;
  battery: Battery | null;
  sims: Sim[];
}

export type MessageStatus = "received" | "sending" | "sent" | "failed";

export interface Message {
  id: string;
  phoneId: string;
  /** The other party: a phone number, short code or sender name. */
  peer: string;
  /** Contact name on the phone, or an empty string. */
  name: string;
  direction: "in" | "out";
  body: string;
  /** `SIM 1`, `SIM 2` or an empty string. */
  sim: string;
  /** The own number at that time, or an empty string when it is unknown. */
  simNumber: string;
  status: MessageStatus;
  error: string | null;
  at: number;
}

export interface Thread {
  phoneId: string;
  peer: string;
  name: string;
  unread: number;
  lastMessage: Message;
}

export type CallPhase = "ringing" | "dialing" | "active" | "ended";

export type CallOutcome =
  /** Was connected and then ended normally. */
  | "completed"
  /** Incoming, nobody answered. */
  | "missed"
  /** Incoming, rejected from Telegram. */
  | "rejected"
  /** Outgoing, ended before the other party answered. */
  | "unanswered"
  /** The phone could not place the call; see `error`. */
  | "failed"
  /** The phone disappeared during the call. */
  | "lost";

export interface Call {
  id: string;
  phoneId: string;
  direction: "in" | "out";
  number: string;
  name: string;
  /** Both as in `Message`. */
  sim: string;
  simNumber: string;
  phase: CallPhase;
  /** Where the call was picked up. Outgoing calls are always `app`. */
  answeredOn: "app" | "phone" | null;
  outcome: CallOutcome | null;
  error: string | null;
  at: number;
  answeredAt: number | null;
  endedAt: number | null;
}

/** `waiting`: no sound yet. `early`: ringback before the carrier connects. */
export type MediaState = "waiting" | "early" | "live";

export type ServerEvent =
  | { type: "ready" }
  | { type: "phone"; phone: Phone }
  | { type: "phone.removed"; id: string }
  | { type: "message"; message: Message }
  | { type: "call"; call: Call }
  | { type: "call.media"; id: string; state: MediaState }
  | { type: "call.error"; id: string; message: string }
  | { type: "call.taken"; id: string };

/**
 * `page` names one opened page for as long as it lives, across reconnects.
 * `resume` marks a request the page repeats by itself after reconnecting: it
 * must not take the sound from another page the user has moved to since.
 */
export type ClientCommand =
  | { type: "auth"; initData: string; page: string }
  | { type: "call.join"; id: string; resume?: boolean }
  | { type: "call.answer"; id: string; resume?: boolean }
  | { type: "call.hangup"; id: string }
  | { type: "call.dtmf"; id: string; digit: string };

/** 20 ms of 8 kHz mono 16-bit little-endian PCM. */
export const AUDIO_SAMPLE_RATE = 8000;
export const AUDIO_FRAME_BYTES = 320;

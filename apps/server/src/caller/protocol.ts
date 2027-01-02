/** What the server and the process of the second account tell each other. */

export type EndReason =
  /** Declined by the owner. */
  | "declined"
  /** Refused at once, because the owner is in another call. */
  | "busy"
  | "unanswered"
  /** Ended by either side after it was accepted. */
  | "finished"
  | "lost";

/** Reasons why the owner cannot be called that only the owner can fix. */
export type Trouble = "login" | "owner" | "privacy";

export type CallerCommand =
  | { type: "ring"; id: string; firstName: string; lastName: string }
  | { type: "hangup"; id: string }
  | { type: "audio"; id: string; frame: Uint8Array };

export type CallerReport =
  | { type: "ready" }
  | { type: "trouble"; trouble: Trouble }
  /** The owner's phone rings, and did not refuse at once. */
  | { type: "ringing"; id: string }
  | { type: "accepted"; id: string }
  | { type: "audio"; id: string; frame: Uint8Array }
  | { type: "ended"; id: string; reason: EndReason }
  /** The process is gone. */
  | { type: "exit" };

export interface CallerLink {
  send(command: CallerCommand): void;
  stop(): Promise<void>;
}

export type StartCaller = (
  report: (report: CallerReport) => void,
) => CallerLink;

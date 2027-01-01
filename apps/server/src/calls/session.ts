import type { CallRow } from "@server/db/schema";
import type { MediaState, ServerEvent } from "@server/types";

/** The phone's audio connection for one call. */
export interface AgentMedia {
  send(data: string | Uint8Array): void;
  close(code: number, reason: string): void;
}

/** One open Mini App page. */
export interface AppClient {
  send(event: ServerEvent): void;
  /** Drops the frame when the connection cannot keep up. */
  sendAudio(frame: Uint8Array): void;
}

/** Everything about a live call that does not survive a restart. */
export interface CallSession {
  call: CallRow;
  agent: AgentMedia | null;
  client: AppClient | null;
  media: MediaState;
  /** The Mini App is responsible for this call, including hanging it up. */
  controlled: boolean;
  /** Reused for every retry, so the phone can tell it is the same request. */
  answerId: string;
  /** The phone accepted the answer on its current audio connection. */
  answered: boolean;
  rejected: boolean;
  hangingUp: boolean;
  /** The phone itself reported the end, so nothing is left to hang up. */
  endedByPhone: boolean;
  answerRetry?: Timer;
  answerDeadline?: Timer;
  clientGrace?: Timer;
  agentGrace?: Timer;
}

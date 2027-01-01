import type { AUDIO_FRAME_BYTES, AUDIO_SAMPLE_RATE } from "@server/types";

/** The sound format of a call, in both directions. */
export const CALL_RATE: typeof AUDIO_SAMPLE_RATE = 8000;
export const FRAME_BYTES: typeof AUDIO_FRAME_BYTES = 320;
export const FRAME_SAMPLES = FRAME_BYTES / 2;

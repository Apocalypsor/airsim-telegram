import { FRAME_SAMPLES } from "@page/modules/calls/audio/format";

/** Collects samples into 20 ms frames of 16-bit sound. */
export class Framer {
  /** Overwritten by the next frame; copy it before pushing more. */
  readonly frame = new Int16Array(FRAME_SAMPLES);
  private filled = 0;

  /** Returns true when `frame` has just become complete. */
  push(sample: number): boolean {
    this.frame[this.filled] = Math.round(
      Math.max(-1, Math.min(1, sample)) * 32767,
    );
    this.filled = (this.filled + 1) % FRAME_SAMPLES;
    return this.filled === 0;
  }
}

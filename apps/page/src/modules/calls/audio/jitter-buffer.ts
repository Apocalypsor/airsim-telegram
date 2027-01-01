import { CALL_RATE, FRAME_SAMPLES } from "@page/modules/calls/audio/format";

const milliseconds = (value: number) => (value * CALL_RATE) / 1000;

const MIN_TARGET = milliseconds(80);
const MAX_TARGET = milliseconds(240);
const GROW = milliseconds(40);
const SHRINK = milliseconds(10);
/** Sound beyond the target by this much is a burst and is skipped at once. */
const MAX_SURPLUS = milliseconds(120);
/** How often a lasting surplus is looked for. */
const WINDOW = milliseconds(1000);
const CALM_WINDOWS = 3;

const FADE_IN = milliseconds(5);
const FADE_OUT = milliseconds(20);
const CROSSFADE = milliseconds(10);
/** A power of two, for cheap wrapping. */
const CAPACITY = 8192;
const MASK = CAPACITY - 1;
/** Leaves room for what was just played, which the fade-out still needs. */
const MAX_QUEUED = CAPACITY - FADE_OUT;

/**
 * Evens out the arrival of sound from the network.
 *
 * Playback starts once `target` is queued. Running dry raises the target, a
 * calm connection lowers it again, and sound that piles up is skipped with a
 * crossfade, so a hiccup never turns into lasting delay.
 */
export class JitterBuffer {
  private readonly ring = new Float32Array(CAPACITY);
  private read = 0;
  private queued = 0;
  private target = MIN_TARGET;
  private playing = false;

  private fadeIn = 0;
  private fadeOut = 0;
  private skip = 0;
  private crossfade = 0;

  private windowLeft = WINDOW;
  private lowest = CAPACITY;
  private calm = 0;

  /** Queued sound in milliseconds. */
  get delay() {
    return (this.queued * 1000) / CALL_RATE;
  }

  /** Sound that is queued before playing starts, in milliseconds. */
  get targetDelay() {
    return (this.target * 1000) / CALL_RATE;
  }

  push(pcm: Int16Array) {
    for (const value of pcm) {
      // Only happens when nothing was played for a while, as in a suspended
      // page that gets all its messages at once.
      if (this.queued === MAX_QUEUED) this.discard(1);

      this.ring[(this.read + this.queued) & MASK] = value / 32768;
      this.queued++;
    }

    const surplus = this.queued - this.target;
    if (this.playing && surplus > MAX_SURPLUS) this.drop(surplus);
  }

  /** The next sample to play. */
  next(): number {
    if (!this.playing) {
      if (this.fadeOut > 0) return this.conceal();
      if (this.queued < this.target) return 0;
      this.discard(this.queued - this.target);
      this.playing = true;
      this.fadeIn = FADE_IN;
      this.resetWindow();
    }

    if (this.queued === 0) {
      this.playing = false;
      this.fadeOut = FADE_OUT;
      this.target = Math.min(MAX_TARGET, this.target + GROW);
      this.calm = 0;
      return this.conceal();
    }

    let sample = this.ring[this.read & MASK] ?? 0;

    if (this.crossfade > 0) {
      const later = this.ring[(this.read + this.skip) & MASK] ?? 0;
      sample += (later - sample) * (1 - (this.crossfade - 1) / CROSSFADE);
      this.crossfade--;
    }

    this.advance(1);

    if (this.skip > 0 && this.crossfade === 0) {
      this.advance(this.skip);
      this.skip = 0;
      this.resetWindow();
    }

    if (this.fadeIn > 0) {
      sample *= 1 - this.fadeIn / FADE_IN;
      this.fadeIn--;
    }

    this.observe();
    return sample;
  }

  /**
   * Plays the last moments backwards while fading out. Going backwards starts
   * exactly where the sound stopped, so there is no click.
   */
  private conceal(): number {
    const back = FADE_OUT - this.fadeOut + 1;
    const gain = this.fadeOut / FADE_OUT;
    this.fadeOut--;
    return (this.ring[(this.read - back) & MASK] ?? 0) * gain;
  }

  /** Trims delay that stayed unused for a whole window. */
  private observe() {
    this.lowest = Math.min(this.lowest, this.queued);
    if (--this.windowLeft > 0) return;

    const surplus = this.lowest - (this.target - FRAME_SAMPLES);
    if (surplus >= FRAME_SAMPLES) this.drop(surplus);

    if (++this.calm >= CALM_WINDOWS) {
      this.calm = 0;
      this.target = Math.max(MIN_TARGET, this.target - SHRINK);
    }
    this.resetWindow();
  }

  /** Skips ahead with a crossfade. What is left over goes the next time. */
  private drop(samples: number) {
    if (this.skip > 0) return;
    this.skip = samples;
    this.crossfade = CROSSFADE;
  }

  /** Skips ahead at once, for when nothing is audible. */
  private discard(samples: number) {
    this.advance(samples);
    this.skip = 0;
    this.crossfade = 0;
  }

  private advance(samples: number) {
    this.read = (this.read + samples) & MASK;
    this.queued -= samples;
  }

  private resetWindow() {
    this.windowLeft = WINDOW;
    this.lowest = CAPACITY;
  }
}

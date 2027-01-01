/** Width of the transition band, as a share of the lower sample rate. */
const TRANSITION = 0.125;
/** Kaiser window for 60 dB: everything that would alias is inaudible. */
const KAISER_BETA = 5.65;
const KAISER_LENGTH = 3.63;

/**
 * Streaming sample-rate converter with a windowed-sinc filter.
 *
 * The rates are reduced to a fraction, so every output sample falls on one of
 * a few fixed positions between input samples. The filter for each position is
 * computed once; afterwards converting allocates nothing.
 */
export class Resampler {
  private readonly phases: number;
  private readonly step: number;
  private readonly taps: number;
  private readonly filters: Float32Array;
  /** The latest `taps` samples, stored twice so they can be read in one run. */
  private readonly history: Float32Array;
  private newest = 0;
  private phase = 0;

  constructor(from: number, to: number) {
    const divisor = greatestCommonDivisor(from, to);
    this.phases = to / divisor;
    this.step = from / divisor;

    const lower = Math.min(from, to);
    this.taps =
      2 * Math.ceil((KAISER_LENGTH * from) / (TRANSITION * lower) / 2);
    this.history = new Float32Array(this.taps * 2);
    this.filters = new Float32Array(this.phases * this.taps);

    const cutoff = ((1 - TRANSITION * 0.2) * lower) / from;
    for (let phase = 0; phase < this.phases; phase++)
      this.design(phase, cutoff);
  }

  /** How many samples a single `push` can produce at most. */
  get burst() {
    return Math.ceil(this.phases / this.step);
  }

  /** Takes one sample, writes what it completes, returns how many it wrote. */
  push(sample: number, output: Float32Array, offset: number): number {
    const { history, taps, filters, phases } = this;

    history[this.newest] = sample;
    history[this.newest + taps] = sample;
    this.newest = (this.newest + 1) % taps;

    let written = 0;

    while (this.phase < phases) {
      const filter = this.phase * taps;
      let sum = 0;
      for (let tap = 0; tap < taps; tap++)
        sum += (history[this.newest + tap] ?? 0) * (filters[filter + tap] ?? 0);

      output[offset + written] = sum;
      written++;
      this.phase += this.step;
    }

    this.phase -= phases;
    return written;
  }

  private design(phase: number, cutoff: number) {
    const half = this.taps / 2;
    const start = phase * this.taps;
    let sum = 0;

    for (let tap = 0; tap < this.taps; tap++) {
      const distance = half - 1 - tap + phase / this.phases;
      const value =
        sinc(cutoff * distance) *
        bessel(
          KAISER_BETA * Math.sqrt(Math.max(0, 1 - (distance / half) ** 2)),
        );
      this.filters[start + tap] = value;
      sum += value;
    }

    // The same level at every position, or the sound would flutter.
    for (let tap = 0; tap < this.taps; tap++)
      this.filters[start + tap] = (this.filters[start + tap] ?? 0) / sum;
  }
}

const greatestCommonDivisor = (left: number, right: number): number =>
  right === 0 ? left : greatestCommonDivisor(right, left % right);

const sinc = (value: number) =>
  value === 0 ? 1 : Math.sin(Math.PI * value) / (Math.PI * value);

/** Zeroth-order modified Bessel function, which shapes the Kaiser window. */
const bessel = (value: number) => {
  let sum = 1;
  let term = 1;

  for (let index = 1; term > sum * 1e-10; index++) {
    term *= (value / (2 * index)) ** 2;
    sum += term;
  }

  return sum;
};

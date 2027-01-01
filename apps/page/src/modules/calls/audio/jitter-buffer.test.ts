import { describe, expect, test } from "bun:test";
import { FRAME_SAMPLES } from "@page/modules/calls/audio/format";
import { JitterBuffer } from "@page/modules/calls/audio/jitter-buffer";

const FREQUENCY = 400;
const AMPLITUDE = 0.5;
/** The steepest step a clean tone of this level can make. */
const MAX_STEP = (AMPLITUDE * 2 * Math.PI * FREQUENCY) / 8000;

/** One endless tone, cut into the frames the network delivers. */
const createSource = () => {
  let position = 0;
  return (frames = 1) =>
    Int16Array.from({ length: FRAME_SAMPLES * frames }, () =>
      Math.round(
        32767 *
          AMPLITUDE *
          Math.sin((2 * Math.PI * FREQUENCY * position++) / 8000),
      ),
    );
};

/** Plays 20 ms per entry; each entry is how many frames arrive before it. */
const play = (buffer: JitterBuffer, arrivals: number[]) => {
  const source = createSource();
  const output: number[] = [];

  for (const frames of arrivals) {
    if (frames > 0) buffer.push(source(frames));
    for (let i = 0; i < FRAME_SAMPLES; i++) output.push(buffer.next());
  }

  return output;
};

const steady = (ticks: number) => new Array<number>(ticks).fill(1);
const longestSilence = (output: number[]) => {
  let run = 0;
  return output.reduce((longest, value) => {
    run = value === 0 ? run + 1 : 0;
    return Math.max(longest, run);
  }, 0);
};
const steepest = (output: number[]) =>
  output.reduce(
    (most, value, i) => Math.max(most, Math.abs(value - (output[i - 1] ?? 0))),
    0,
  );

describe("jitter buffer", () => {
  test("starts after 80 ms and then plays without a gap", () => {
    const output = play(new JitterBuffer(), steady(100));
    const first = output.findIndex((value) => value !== 0);

    expect(first).toBeGreaterThanOrEqual(480);
    expect(first).toBeLessThan(500);
    expect(longestSilence(output.slice(500))).toBeLessThanOrEqual(1);
    expect(steepest(output)).toBeLessThan(MAX_STEP * 1.2);
  });

  test("hides arrivals that are up to 60 ms late", () => {
    const buffer = new JitterBuffer();
    play(buffer, [...steady(20), ...[0, 0, 3, 1, 0, 2, 1, 0, 0, 3], 1]);

    expect(buffer.targetDelay).toBe(80);
  });

  test("a long gap fades out, raises the target and recovers", () => {
    const buffer = new JitterBuffer();
    const gap = new Array<number>(50).fill(0);
    const output = play(buffer, [...steady(50), ...gap, ...steady(50)]);

    expect(buffer.targetDelay).toBe(120);
    expect(steepest(output)).toBeLessThan(MAX_STEP * 1.2);
    expect(Math.max(...output.slice(-FRAME_SAMPLES))).toBeGreaterThan(0.4);
  });

  test("the target stops growing at 240 ms and shrinks when calm", () => {
    const buffer = new JitterBuffer();
    const hiccup = [...steady(20), ...new Array<number>(20).fill(0)];
    play(buffer, new Array(10).fill(hiccup).flat());
    expect(buffer.targetDelay).toBe(240);

    play(buffer, steady(50 * 60));
    expect(buffer.targetDelay).toBe(80);
    expect(buffer.delay).toBeLessThanOrEqual(120);
  });

  test("a burst does not stay as delay and is skipped without a click", () => {
    const buffer = new JitterBuffer();
    // Half a second is held back and then delivered at once.
    const output = play(buffer, [
      ...steady(50),
      ...new Array<number>(25).fill(0),
      26,
      ...steady(25),
      20,
      ...steady(10),
    ]);

    expect(buffer.delay).toBeLessThanOrEqual(buffer.targetDelay + 20);
    expect(steepest(output)).toBeLessThan(MAX_STEP * 2.1);
  });

  test("a small lasting surplus is trimmed within seconds", () => {
    const buffer = new JitterBuffer();
    play(buffer, [...steady(20), 5, ...steady(50 * 3)]);

    expect(buffer.delay).toBeLessThanOrEqual(100);
  });

  test("survives a flood of sound while nothing is played", () => {
    const buffer = new JitterBuffer();
    play(buffer, steady(10));
    const source = createSource();
    for (let i = 0; i < 1000; i++) buffer.push(source());
    play(buffer, steady(5));

    expect(buffer.delay).toBeLessThanOrEqual(buffer.targetDelay + 20);
  });
});

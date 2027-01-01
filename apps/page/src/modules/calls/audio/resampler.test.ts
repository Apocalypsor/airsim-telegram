import { describe, expect, test } from "bun:test";
import { Resampler } from "@page/modules/calls/audio/resampler";

const SECONDS = 1;

const tone = (frequency: number, rate: number, amplitude = 0.5) =>
  Float32Array.from(
    { length: rate * SECONDS },
    (_, i) => amplitude * Math.sin((2 * Math.PI * frequency * i) / rate),
  );

const convert = (input: Float32Array, from: number, to: number) => {
  const resampler = new Resampler(from, to);
  const output = new Float32Array(to * SECONDS + resampler.burst);
  let count = 0;
  for (const sample of input) count += resampler.push(sample, output, count);
  // Skip the filter filling up.
  return output.subarray(to / 10, count);
};

/** Amplitude of one frequency, by correlation. */
const level = (samples: Float32Array, frequency: number, rate: number) => {
  let real = 0;
  let imaginary = 0;
  samples.forEach((sample, i) => {
    const angle = (2 * Math.PI * frequency * i) / rate;
    real += sample * Math.cos(angle);
    imaginary += sample * Math.sin(angle);
  });
  return (2 * Math.hypot(real, imaginary)) / samples.length;
};

const rms = (samples: Float32Array) =>
  Math.sqrt(samples.reduce((sum, v) => sum + v * v, 0) / samples.length);

describe.each([44_100, 48_000])("at %i Hz", (rate) => {
  test.each([
    ["microphone", rate, 8000],
    ["speaker", 8000, rate],
  ])("the %s keeps a 1 kHz tone", (_, from, to) => {
    const output = convert(tone(1000, from), from, to);

    expect(level(output, 1000, to)).toBeCloseTo(0.5, 2);
    // Nothing but the tone: no images, no distortion.
    expect(rms(output)).toBeCloseTo(0.5 / Math.SQRT2, 2);
  });

  test("produces exactly the expected number of samples", () => {
    const resampler = new Resampler(rate, 8000);
    const output = new Float32Array(1);
    let count = 0;
    for (let i = 0; i < rate; i++) count += resampler.push(0, output, 0);
    expect(count).toBe(8000);
  });

  test("speech near the edge of the band survives", () => {
    const output = convert(tone(3200, rate), rate, 8000);
    expect(level(output, 3200, 8000)).toBeGreaterThan(0.45);
  });

  test("a 6 kHz tone does not fold into the call", () => {
    const output = convert(tone(6000, rate), rate, 8000);
    // It would appear at 2 kHz.
    expect(rms(output)).toBeLessThan(0.5 * 0.002);
  });

  test("playing 3 kHz leaves no mirror image at 5 kHz", () => {
    const output = convert(tone(3000, 8000), 8000, rate);
    expect(level(output, 3000, rate)).toBeCloseTo(0.5, 2);
    expect(level(output, 5000, rate)).toBeLessThan(0.5 * 0.002);
  });
});

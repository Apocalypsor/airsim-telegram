/** Test sounds: each direction gets its own pitch so that a mix-up shows. */
export const CALLER_HZ = 1000;
export const MICROPHONE_HZ = 440;

/** 16-bit samples of a sine wave, continuous across successive calls. */
export const toneSamples = (
  frequency: number,
  sampleRate: number,
  start: number,
  count: number,
) =>
  Int16Array.from({ length: count }, (_, index) =>
    Math.round(
      12_000 *
        Math.sin((2 * Math.PI * frequency * (start + index)) / sampleRate),
    ),
  );

/** How much of the signal's energy sits at one frequency, from 0 to 1. */
export const toneShare = (
  samples: Int16Array,
  frequency: number,
  sampleRate: number,
) => {
  const step = (2 * Math.PI * frequency) / sampleRate;
  let real = 0;
  let imaginary = 0;
  let energy = 0;

  samples.forEach((sample, index) => {
    real += sample * Math.cos(step * index);
    imaginary += sample * Math.sin(step * index);
    energy += sample * sample;
  });

  return energy === 0
    ? 0
    : (2 * (real * real + imaginary * imaginary)) / (samples.length * energy);
};

export const loudness = (samples: Int16Array) =>
  Math.sqrt(
    samples.reduce((sum, sample) => sum + sample * sample, 0) /
      Math.max(1, samples.length),
  );

/**
 * A WAV file for Chromium's fake microphone. The tone comes in syllable-like
 * bursts because noise suppression removes a steady one.
 */
export const microphoneWav = () => {
  const rate = 48_000;
  const samples = toneSamples(MICROPHONE_HZ, rate, 0, rate * 2).map(
    (sample, index) => (index % (rate / 2) < rate * 0.35 ? sample : 0),
  );
  const header = Buffer.alloc(44);
  header.write("RIFF", 0);
  header.writeUInt32LE(36 + samples.byteLength, 4);
  header.write("WAVEfmt ", 8);
  header.writeUInt32LE(16, 16);
  header.writeUInt16LE(1, 20);
  header.writeUInt16LE(1, 22);
  header.writeUInt32LE(rate, 24);
  header.writeUInt32LE(rate * 2, 28);
  header.writeUInt16LE(2, 32);
  header.writeUInt16LE(16, 34);
  header.write("data", 36);
  header.writeUInt32LE(samples.byteLength, 40);
  return Buffer.concat([header, Buffer.from(samples.buffer)]);
};

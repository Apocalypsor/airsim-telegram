import { CALL_RATE } from "@page/modules/calls/audio/format";
import { Framer } from "@page/modules/calls/audio/framer";
import { JitterBuffer } from "@page/modules/calls/audio/jitter-buffer";
import { Resampler } from "@page/modules/calls/audio/resampler";

/** Sound to play, a new mute state, or the end of the call. */
export type ProcessorMessage = ArrayBuffer | { muted: boolean } | "stop";

// The DOM library does not describe the scope worklets run in.
declare const sampleRate: number;
declare const registerProcessor: (
  name: string,
  processor: new () => AudioWorkletProcessor,
) => void;
declare class AudioWorkletProcessor {
  readonly port: MessagePort;
}

const QUANTUM = 128;

class CallProcessor extends AudioWorkletProcessor {
  private readonly toCall = new Resampler(sampleRate, CALL_RATE);
  private readonly fromCall = new Resampler(CALL_RATE, sampleRate);
  private readonly framer = new Framer();
  private readonly jitter = new JitterBuffer();
  private readonly captured = new Float32Array(this.toCall.burst);
  private readonly pending = new Float32Array(QUANTUM + this.fromCall.burst);
  private pendingCount = 0;
  private muted = false;
  private running = true;

  constructor() {
    super();
    this.port.onmessage = ({ data }: MessageEvent<ProcessorMessage>) => {
      if (data instanceof ArrayBuffer) this.jitter.push(new Int16Array(data));
      else if (data === "stop") this.running = false;
      else this.muted = data.muted;
    };
  }

  process(inputs: Float32Array[][], outputs: Float32Array[][]) {
    this.capture(inputs[0]?.[0]);
    const speaker = outputs[0]?.[0];
    if (speaker) this.play(speaker);
    return this.running;
  }

  /** Keeps the pace even without a microphone: silence is sent, not nothing. */
  private capture(microphone: Float32Array | undefined) {
    for (let i = 0; i < QUANTUM; i++) {
      const count = this.toCall.push(microphone?.[i] ?? 0, this.captured, 0);

      for (let j = 0; j < count; j++)
        if (this.framer.push(this.muted ? 0 : (this.captured[j] ?? 0)))
          // Posting copies, so the same frame can be filled again.
          this.port.postMessage(this.framer.frame);
    }
  }

  private play(speaker: Float32Array) {
    while (this.pendingCount < QUANTUM)
      this.pendingCount += this.fromCall.push(
        this.jitter.next(),
        this.pending,
        this.pendingCount,
      );

    for (let i = 0; i < QUANTUM; i++) speaker[i] = this.pending[i] ?? 0;
    this.pending.copyWithin(0, QUANTUM, this.pendingCount);
    this.pendingCount -= QUANTUM;
  }
}

registerProcessor("call", CallProcessor);

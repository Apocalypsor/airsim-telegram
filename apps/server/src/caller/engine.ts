import { AUDIO_FRAME_BYTES, AUDIO_SAMPLE_RATE } from "@server/types";
import {
  ConnectionState,
  MediaSource,
  NTgCalls,
  type RTCServer,
  StreamDevice,
  StreamMode,
} from "ntgcalls";

export interface EngineEvents {
  /** To be passed to the other side through Telegram. */
  signaling(data: Uint8Array): void;
  connected(): void;
  /** Gone for now; the library keeps trying to reconnect. */
  interrupted(): void;
  lost(): void;
  /** What the other side says, as one frame of `AUDIO_FRAME_BYTES`. */
  audio(frame: Uint8Array): void;
}

/** The library tells its calls apart by this, and there is only one. */
const PEER = 1n;
/** It takes and gives 10 ms at a time, half of our frames. */
const TICK_BYTES = AUDIO_FRAME_BYTES / 2;
const AUDIO = {
  mediaSource: MediaSource.EXTERNAL,
  sampleRate: AUDIO_SAMPLE_RATE,
  channelCount: 1,
  input: "",
  keepOpen: true,
};

/**
 * The encrypted sound of one outgoing Telegram call. The library aborts the
 * whole process when it exits, so this must never run inside the server.
 */
export class CallEngine {
  readonly protocol = NTgCalls.getProtocol();
  private readonly library = new NTgCalls();
  private heard: Uint8Array[] = [];

  constructor(events: EngineEvents) {
    this.library.onSignalingData((_, data) => events.signaling(data));
    this.library.onConnectionChange((_, { state }) => {
      if (state === ConnectionState.CONNECTED) events.connected();
      else if (state === ConnectionState.CONNECTING) events.interrupted();
      else events.lost();
    });
    this.library.onFrames((_, mode, _device, frames) => {
      if (mode !== StreamMode.PLAYBACK) return;
      for (const { data } of frames) {
        this.heard.push(data);
        if (this.heard.length < 2) continue;
        events.audio(Buffer.concat(this.heard));
        this.heard = [];
      }
    });
  }

  /** Returns the hash that announces our half of the key. */
  async offer(dh: { g: number; p: Uint8Array; random: Uint8Array }) {
    await this.library.createP2pCall(PEER);
    for (const mode of [StreamMode.CAPTURE, StreamMode.PLAYBACK])
      await this.library.setStreamSources(PEER, mode, { microphone: AUDIO });
    return this.library.initExchange(
      PEER,
      { g: dh.g, p: list(dh.p), random: list(dh.random) },
      // Declared as required, but an outgoing call has none.
      null as unknown as Buffer,
    );
  }

  /** Takes the other half of the key and returns ours. */
  exchange(other: Uint8Array) {
    return this.library.exchangeKeys(PEER, list(other), 0n);
  }

  connect(
    servers: RTCServer[],
    versions: string[],
    direct: boolean,
    parameters: string | undefined,
  ) {
    return this.library.connectP2p(
      PEER,
      servers,
      versions,
      direct,
      (parameters ?? null) as string,
    );
  }

  signal(data: Uint8Array) {
    return this.library.sendSignalingData(PEER, list(data));
  }

  async play(frame: Uint8Array) {
    for (let at = 0; at < frame.length; at += TICK_BYTES)
      await this.library.sendExternalFrame(
        PEER,
        StreamDevice.MICROPHONE,
        list(frame.subarray(at, at + TICK_BYTES)),
        {
          absoluteCaptureTimestampMs: BigInt(Date.now()),
          rotation: 0,
          width: 0,
          height: 0,
        },
      );
  }

  stop() {
    return this.library.stop(PEER);
  }
}

/** The declared type is `Buffer`, but the library only accepts arrays. */
export const list = (data: Uint8Array) => Array.from(data) as unknown as Buffer;

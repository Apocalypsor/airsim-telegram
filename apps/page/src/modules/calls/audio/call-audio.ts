import { requestMicrophone } from "@page/modules/calls/audio/microphone";
import { AudioOutput } from "@page/modules/calls/audio/output";
import type { ProcessorMessage } from "@page/modules/calls/audio/worklet";
import workletUrl from "@page/modules/calls/audio/worklet.ts?worker&url";

/**
 * `blocked` means that the system took the sound away and only gives it back
 * after a tap.
 */
export type AudioHealth = "starting" | "running" | "recovering" | "blocked";

interface Options {
  onFrame: (frame: Int16Array<ArrayBuffer>) => void;
  onHealth: (health: AudioHealth) => void;
}

type AudioSession = { type: "auto" | "play-and-record" };

const CHECK_MS = 500;
/** Frames come every 20 ms, so this long without one means it has stopped. */
const SILENT_MS = 1000;
/** iOS often resumes by itself; only ask for a tap once it clearly did not. */
const GIVE_UP_MS = 3000;
/** iOS mutes the track for a moment while it starts or switches devices. */
const MUTED_MS = 1500;

/** Column and row frequencies of each key. */
const ROWS = [697, 770, 852, 941];
const COLUMNS = [1209, 1336, 1477];
const KEYS = "123456789*0#";

/** Microphone and loudspeaker of one call. */
export class CallAudio {
  /** Settles when the microphone is allowed, or with a `MicrophoneError`. */
  readonly ready: Promise<void>;
  readonly output = new AudioOutput();

  private context: AudioContext;
  private stream: MediaStream | null = null;
  private source: MediaStreamAudioSourceNode | null = null;
  private node: AudioWorkletNode | null = null;
  private volume: GainNode | null = null;

  private health: AudioHealth = "starting";
  private muted = false;
  private closed = false;
  /** The lost microphone was already asked for again. */
  private renewed = false;
  private frameAt = 0;
  private trackFailedAt: number | null = null;
  private timer: ReturnType<typeof setInterval> | undefined;

  /**
   * Must be created directly inside a tap, before anything is awaited:
   * browsers only let sound start, and iOS only resumes a context, that way.
   */
  constructor(private readonly options: Options) {
    setAudioSession("play-and-record");
    this.context = openContext();
    this.ready = this.start(requestMicrophone());
  }

  /** Sound from the other side. */
  play(frames: ArrayBuffer) {
    this.post(frames, [frames]);
  }

  setMuted(muted: boolean) {
    this.muted = muted;
    this.post({ muted });
  }

  /** The tone of a key, only for the person pressing it. */
  playKey(key: string) {
    const index = KEYS.indexOf(key);
    if (index < 0 || !this.volume) return;

    const { context } = this;
    const end = context.currentTime + 0.14;
    const level = new GainNode(context, { gain: 0.08 });
    level.gain.setValueAtTime(0.08, end - 0.03);
    level.gain.linearRampToValueAtTime(0, end);
    level.connect(this.volume);

    for (const frequency of [ROWS[Math.floor(index / 3)], COLUMNS[index % 3]]) {
      const tone = new OscillatorNode(context, { frequency });
      tone.connect(level);
      tone.start();
      tone.stop(end);
    }
  }

  /**
   * Starts over with a new context. Also has to run directly inside a tap,
   * because that is the only thing an interrupted iOS page still accepts.
   */
  async restart() {
    setAudioSession("play-and-record");
    const previous = this.context;
    this.context = openContext();
    const stream = trackWorks(this.stream)
      ? Promise.resolve(this.stream as MediaStream)
      : requestMicrophone();

    this.setHealth("recovering");
    this.disconnect();
    previous.onstatechange = null;
    void previous.close();

    try {
      await this.start(stream);
    } catch {
      this.setHealth("blocked");
    }
  }

  close() {
    if (this.closed) return;
    this.closed = true;
    clearInterval(this.timer);
    document.removeEventListener("visibilitychange", this.check);
    this.disconnect();
    this.output.release();
    stopTracks(this.stream);
    void this.context.close();
    setAudioSession("auto");
  }

  private async start(microphone: Promise<MediaStream>) {
    const { context } = this;
    const loaded = context.audioWorklet.addModule(workletUrl);
    // The microphone decides; a failing module is reported after it.
    loaded.catch(() => {});

    const stream = await microphone;
    if (this.closed) return stopTracks(stream);
    if (stream !== this.stream) stopTracks(this.stream);
    this.stream = stream;

    await loaded;
    if (this.closed || this.context !== context) return;

    this.node = new AudioWorkletNode(context, "call", {
      numberOfInputs: 1,
      numberOfOutputs: 1,
      outputChannelCount: [1],
      channelCount: 1,
      channelCountMode: "explicit",
    });
    this.node.port.onmessage = ({
      data,
    }: MessageEvent<Int16Array<ArrayBuffer>>) => {
      this.frameAt = Date.now();
      if (this.health !== "running") this.check();
      this.options.onFrame(data);
    };
    this.setMuted(this.muted);
    this.connectMicrophone(stream);

    this.volume = new GainNode(context);
    this.node.connect(this.volume);
    this.output.attach(context, this.volume);

    this.frameAt = Date.now();
    context.onstatechange = this.check;
    document.addEventListener("visibilitychange", this.check);
    clearInterval(this.timer);
    this.timer = setInterval(this.check, CHECK_MS);
    this.check();
  }

  private connectMicrophone(stream: MediaStream) {
    this.source?.disconnect();
    // Kept in a field: WebKit may otherwise collect the node during the call.
    this.source = this.context.createMediaStreamSource(stream);
    if (this.node) this.source.connect(this.node);
  }

  /**
   * The one place that decides whether sound is flowing. iOS suspends the
   * context, mutes the track or stalls the worklet when the page goes to the
   * background or another app takes over; all of them end up here.
   */
  private readonly check = () => {
    // Nothing can be repaired while hidden, and timers hardly run.
    if (this.closed || document.hidden) {
      this.frameAt = Date.now();
      return;
    }

    const now = Date.now();
    if (this.context.state !== "running") this.context.resume().catch(() => {});

    if (trackWorks(this.stream)) {
      this.trackFailedAt = null;
      this.renewed = false;
    } else this.trackFailedAt ??= now;

    const silentFor = now - this.frameAt;
    const brokenFor =
      this.trackFailedAt === null ? 0 : now - this.trackFailedAt;

    if (silentFor < SILENT_MS && brokenFor === 0) this.setHealth("running");
    else if (silentFor > GIVE_UP_MS || brokenFor > MUTED_MS + GIVE_UP_MS)
      this.setHealth("blocked");
    else if (silentFor >= SILENT_MS || brokenFor > MUTED_MS)
      this.setHealth(this.health === "blocked" ? "blocked" : "recovering");

    if (brokenFor > MUTED_MS) void this.renewMicrophone();
  };

  /** Replaces a track the system has taken away. Tried once per loss. */
  private async renewMicrophone() {
    if (this.renewed) return;
    this.renewed = true;

    try {
      const stream = await requestMicrophone();
      if (this.closed) return stopTracks(stream);
      stopTracks(this.stream);
      this.stream = stream;
      this.connectMicrophone(stream);
    } catch {
      // `check` reports the loss, and a tap tries again.
    }
  }

  private disconnect() {
    this.post("stop");
    if (this.node) this.node.port.onmessage = null;
    this.source?.disconnect();
    this.node?.disconnect();
    this.volume?.disconnect();
    this.node = null;
    this.source = null;
    this.volume = null;
  }

  private post(message: ProcessorMessage, transfer: Transferable[] = []) {
    this.node?.port.postMessage(message, transfer);
  }

  private setHealth(health: AudioHealth) {
    if (this.health === health || this.closed) return;
    this.health = health;
    this.options.onHealth(health);
  }
}

const openContext = () => {
  const context = new AudioContext({ latencyHint: "interactive" });
  context.resume().catch(() => {});
  // WebKit only considers a context unlocked after it has played something.
  const silence = new AudioBufferSourceNode(context, {
    buffer: new AudioBuffer({ length: 1, sampleRate: context.sampleRate }),
  });
  silence.connect(context.destination);
  silence.start();
  return context;
};

/**
 * Tells iOS that this page records and plays at the same time. Without it the
 * sound changes route or stops when the microphone opens.
 */
const setAudioSession = (type: AudioSession["type"]) => {
  const { audioSession } = navigator as { audioSession?: AudioSession };
  if (audioSession) audioSession.type = type;
};

const trackWorks = (stream: MediaStream | null) => {
  const track = stream?.getAudioTracks()[0];
  return track !== undefined && track.readyState === "live" && !track.muted;
};

const stopTracks = (stream: MediaStream | null) => {
  for (const track of stream?.getTracks() ?? []) track.stop();
};

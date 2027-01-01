const RECEIVER = /receiver|earpiece|handset|听筒|聽筒|受话器/i;

/**
 * Chooses between the loudspeaker and the earpiece.
 *
 * Calls play through the audio context, which on iPhones always means the
 * loudspeaker. Only a media element can be sent to another device there, so
 * the earpiece gets its sound through one. Everywhere else the system decides
 * and there is nothing to switch.
 */
export class AudioOutput {
  private readonly element = new Audio();
  private receiverId: string | null = null;
  private context: AudioContext | null = null;
  private source: AudioNode | null = null;
  private stream: MediaStreamAudioDestinationNode | null = null;
  speaker = true;

  /** Device names are only available once the microphone is allowed. */
  async detect(): Promise<boolean> {
    if (typeof this.element.setSinkId !== "function") return false;
    const devices = await navigator.mediaDevices.enumerateDevices();
    this.receiverId =
      devices.find(
        ({ kind, label }) => kind === "audiooutput" && RECEIVER.test(label),
      )?.deviceId || null;
    return this.receiverId !== null;
  }

  attach(context: AudioContext, source: AudioNode) {
    this.context = context;
    this.source = source;
    this.stream = null;
    source.connect(context.destination);
    if (!this.speaker) void this.playThroughReceiver();
  }

  /** Has to run inside a tap: selecting a device needs one. */
  async setSpeaker(on: boolean): Promise<boolean> {
    if (!on) return this.playThroughReceiver();

    if (this.stream && this.context) {
      this.source?.disconnect(this.stream);
      this.source?.connect(this.context.destination);
      this.stream = null;
    }
    this.release();
    this.speaker = true;
    return true;
  }

  release() {
    this.element.pause();
    this.element.srcObject = null;
  }

  private async playThroughReceiver() {
    const { context, source, element, receiverId } = this;
    if (!context || !source || !receiverId) return false;

    const stream = context.createMediaStreamDestination();
    element.srcObject = stream.stream;

    try {
      await Promise.all([element.setSinkId(receiverId), element.play()]);
    } catch {
      this.release();
      return false;
    }

    // Switched only now, so that a refusal never leaves the call silent.
    if (this.context !== context) return false;
    source.connect(stream);
    source.disconnect(context.destination);
    this.stream = stream;
    this.speaker = false;
    return true;
  }
}

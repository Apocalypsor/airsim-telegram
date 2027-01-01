import { CALLER_HZ, toneSamples } from "./tone";

const HELLO_BYTES = 12;
const RATE = 8000;
const FRAME_SAMPLES = 160;
const FRAME_MS = 20;

interface Line {
  hello: Buffer;
  timer?: Timer;
  position: number;
}

/**
 * Stands in for the app's privileged audio process on 127.0.0.1:7580, which
 * needs a real modem. The app connects to it exactly as it does on a phone:
 * the caller is a steady tone, and what the app plays to the caller is kept.
 */
export const startAudioBridge = () => {
  let heard: Buffer[] = [];
  let sessions = 0;

  const server = Bun.listen<Line>({
    hostname: "127.0.0.1",
    port: 0,
    socket: {
      open(socket) {
        socket.data = { hello: Buffer.alloc(0), position: 0 };
      },
      data(socket, chunk) {
        const line = socket.data;

        if (line.hello.length >= HELLO_BYTES) {
          heard.push(Buffer.from(chunk));
          return;
        }

        line.hello = Buffer.concat([line.hello, chunk]);
        if (line.hello.length < HELLO_BYTES) return;

        sessions += 1;
        socket.write("TELESIMREADY");
        line.timer = setInterval(() => {
          const samples = toneSamples(
            CALLER_HZ,
            RATE,
            line.position,
            FRAME_SAMPLES,
          );
          line.position += FRAME_SAMPLES;
          socket.write(new Uint8Array(samples.buffer));
        }, FRAME_MS);
      },
      // Readiness probes connect and leave without a word.
      close: (socket) => clearInterval(socket.data.timer),
      error: (socket) => clearInterval(socket.data.timer),
    },
  });

  return {
    port: server.port,
    get sessions() {
      return sessions;
    },
    /** What the caller hears from now on, for the given time. */
    async listen(milliseconds: number) {
      heard = [];
      await Bun.sleep(milliseconds);
      const bytes = Buffer.concat(heard);
      return new Int16Array(
        new Uint8Array(bytes.subarray(0, bytes.length & ~1)).buffer,
      );
    },
    stop: () => server.stop(true),
  };
};

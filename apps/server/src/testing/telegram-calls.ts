import { randomBytes } from "node:crypto";
import { Long, type tl } from "@mtcute/bun";
import { TelegramCall } from "@server/caller/call";
import { list } from "@server/caller/engine";
import { AUDIO_SAMPLE_RATE } from "@server/types";
import { MediaSource, NTgCalls, StreamDevice, StreamMode } from "ntgcalls";

/**
 * Runs in a process of its own, because the library aborts when it exits.
 * Prints what `TelegramCall` reports in one call per scenario. Telegram is
 * replaced; the iPhone at the other end is the same library.
 */
type Scenario =
  "talk" | "remote" | "declined" | "busy" | "waiting" | "refused" | "cancelled";

const PEER = 1n;
const ID = Long.fromNumber(7);
const ACCESS = Long.fromNumber(9);
const TICK = AUDIO_SAMPLE_RATE / 100;
/** The prime Telegram hands out. */
const PRIME = Buffer.from(
  "C71CAEB9C6B1C9048E6C522F70F13F73980D40238E3E21C14934D037563D930F48198A0AA7C14058229493D22530F4DBFA336F6E0AC925139543AED44CCE7C3720FD51F69458705AC68CD4FE6B6B13ABDC9746512969328454F18FAF8C595F642477FE96BB2A941D5BCD1D4AC8CC49880708FA9B378E3C4F3A9060BEE67CF9A4A4A695811051907E162753B56B0F6B410DBA74D8A84B2A14B3144E0EF1284754FD17ED950D5965B4B9DD46582DB1178D169C6BC465B0D6FF9CA3928FEF5B9AE4E418FC15E83EBEA0F87FA9FF5EED70050DED2849F47BF959D956850CE929851F0D8115F635B105EE2E4E15D04B2454BF6F4FADF034B10403119CD8E3B92FCC5B",
  "hex",
);
const AUDIO = {
  mediaSource: MediaSource.EXTERNAL,
  sampleRate: AUDIO_SAMPLE_RATE,
  channelCount: 1,
  input: "",
  keepOpen: true,
};

const run = async (scenario: Scenario) => {
  const listeners = new Set<(info: { update: tl.TypeUpdate }) => void>();
  const iphone = new NTgCalls();
  const protocol = NTgCalls.getProtocol();
  const requests: string[] = [];
  const seen: string[] = [];
  const atServer: Uint8Array[] = [];
  const atPhone: Uint8Array[] = [];
  const ended = Promise.withResolvers<void>();

  // Every message takes a different time, so they also overtake each other.
  const travel = () => Bun.sleep(10 + Math.random() * 40);
  const push = async (update: object) => {
    await travel();
    for (const listener of listeners)
      listener({ update: update as tl.TypeUpdate });
  };
  const state = (phoneCall: object) =>
    push({
      _: "updatePhoneCall",
      phoneCall: { id: ID, accessHash: ACCESS, ...phoneCall },
    });
  const discard = (reason: string) =>
    state({
      _: "phoneCallDiscarded",
      reason: { _: `phoneCallDiscardReason${reason}` },
    });

  iphone.onSignalingData(
    (_, data) =>
      void push({
        _: "updatePhoneCallSignalingData",
        phoneCallId: ID,
        data: new Uint8Array(data),
      }),
  );
  iphone.onFrames((_, mode, _device, frames) => {
    if (mode === StreamMode.PLAYBACK)
      atPhone.push(...frames.map(({ data }) => data));
  });

  const pickUp = async (gAHash: Uint8Array) => {
    await iphone.createP2pCall(PEER);
    for (const mode of [StreamMode.CAPTURE, StreamMode.PLAYBACK])
      await iphone.setStreamSources(PEER, mode, { microphone: AUDIO });
    const gB = await iphone.initExchange(
      PEER,
      { g: 3, p: list(PRIME), random: list(randomBytes(256)) },
      list(gAHash),
    );
    await state({ _: "phoneCallAccepted", gB: new Uint8Array(gB) });
  };

  const react = async (gAHash: Uint8Array) => {
    await state({ _: "phoneCallWaiting", receiveDate: 1 });
    if (scenario === "busy") return discard("Busy");
    if (scenario === "waiting" || scenario === "cancelled") return;
    await Bun.sleep(1_100);
    return scenario === "declined" ? discard("Busy") : pickUp(gAHash);
  };

  const answer = async (request: tl.RpcMethod) => {
    switch (request._) {
      case "messages.getDhConfig":
        return {
          _: "messages.dhConfig",
          g: 3,
          p: new Uint8Array(PRIME),
          random: new Uint8Array(randomBytes(256)),
        };
      case "phone.requestCall":
        if (scenario === "refused") throw new Error("refused");
        void react(request.gAHash);
        // The updates above can arrive first.
        await Bun.sleep(40);
        return {
          phoneCall: { _: "phoneCallWaiting", id: ID, accessHash: ACCESS },
        };
      case "phone.confirmCall":
        await iphone.exchangeKeys(
          PEER,
          list(request.gA),
          BigInt(request.keyFingerprint.toString()),
        );
        void iphone.connectP2p(
          PEER,
          [],
          protocol.libraryVersions,
          true,
          null as unknown as string,
        );
        return {
          phoneCall: {
            _: "phoneCall",
            p2pAllowed: true,
            protocol: { libraryVersions: protocol.libraryVersions },
            // Out of reach, but both kinds have to be understood.
            connections: [
              {
                _: "phoneConnectionWebrtc",
                id: Long.ONE,
                ip: "192.0.2.1",
                ipv6: "",
                port: 1400,
                username: "u",
                password: "p",
                turn: true,
              },
              {
                _: "phoneConnection",
                id: Long.fromNumber(2),
                ip: "192.0.2.2",
                ipv6: "",
                port: 598,
                peerTag: new Uint8Array(16),
              },
            ],
          },
        };
      case "phone.sendSignalingData":
        await iphone.sendSignalingData(PEER, list(request.data));
        return true;
      default:
        return true;
    }
  };

  const telegram = {
    onRawUpdate: {
      add: (listener: never) => listeners.add(listener),
      remove: (listener: never) => listeners.delete(listener),
    },
    call: async (request: tl.RpcMethod) => {
      if (request._ === "phone.discardCall")
        requests.push(request.reason._.replace("phoneCallDiscardReason", ""));
      await travel();
      return answer(request);
    },
  } as unknown as ConstructorParameters<typeof TelegramCall>[0];

  const call = new TelegramCall(
    telegram,
    { _: "inputUserSelf" },
    {
      ringing: () => seen.push("ringing"),
      accepted: () => seen.push("accepted"),
      audio: (frame) => atServer.push(frame),
      ended: (reason) => {
        seen.push(reason);
        ended.resolve();
      },
    },
  );
  // Before Telegram has even created the call.
  if (scenario === "cancelled") void call.hangUp();
  await call.requested.catch(() => seen.push("refused"));

  if (scenario === "talk" || scenario === "remote") {
    const quiet = () =>
      loudness(atPhone, 440) < 1_000 || loudness(atServer, 1_000) < 1_000;
    for (let tick = 0; quiet() && tick < 500; tick++) {
      call.play(Buffer.concat([tone(440, tick * 2), tone(440, tick * 2 + 1)]));
      for (const half of [0, 1])
        iphone
          .sendExternalFrame(
            PEER,
            StreamDevice.MICROPHONE,
            list(tone(1_000, tick * 2 + half)),
            {
              absoluteCaptureTimestampMs: 0n,
              rotation: 0,
              width: 0,
              height: 0,
            },
          )
          .catch(() => {});
      await Bun.sleep(20);
    }
    if (scenario === "talk") await call.hangUp();
    else await discard("Hangup");
  }
  if (scenario === "waiting") {
    await Bun.sleep(1_200);
    await call.hangUp();
  }
  await ended.promise;
  await iphone.stop(PEER).catch(() => {});

  console.log(
    JSON.stringify({
      scenario,
      seen,
      discarded: requests,
      listeners: listeners.size,
      frame: atServer[0]?.byteLength ?? 0,
      heardAtPhone: pitch(atPhone),
      heardAtServer: pitch(atServer),
    }),
  );
};

const tone = (hertz: number, tick: number) =>
  new Uint8Array(
    Int16Array.from(
      { length: TICK },
      (_, sample) =>
        9_000 *
        Math.sin(
          (2 * Math.PI * hertz * (tick * TICK + sample)) / AUDIO_SAMPLE_RATE,
        ),
    ).buffer,
  );

/** The strength of one tone in the last half second. */
const loudness = (frames: Uint8Array[], hertz: number) => {
  const pcm = new Int16Array(
    new Uint8Array(Buffer.concat(frames)).buffer,
  ).slice(-AUDIO_SAMPLE_RATE / 2);
  let real = 0;
  let imaginary = 0;
  pcm.forEach((value, index) => {
    const angle = (2 * Math.PI * hertz * index) / AUDIO_SAMPLE_RATE;
    real += value * Math.cos(angle);
    imaginary += value * Math.sin(angle);
  });
  return pcm.length ? (2 * Math.hypot(real, imaginary)) / pcm.length : 0;
};

const pitch = (frames: Uint8Array[]) =>
  [440, 1_000].filter((hertz) => loudness(frames, hertz) > 500);

for (const scenario of process.argv.slice(2)) await run(scenario as Scenario);
process.kill(process.pid, "SIGKILL");

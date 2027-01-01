import { join } from "node:path";
import { signInitData } from "@server/testing/telegram";
import { type BrowserContext, chromium, type Page } from "playwright";
import { BOT_TOKEN, OWNER } from "./server";
import { microphoneWav } from "./tone";
import { until } from "./until";

/** Listens to everything the page plays, without the page knowing. */
const tapSpeakers = () => {
  const taps: AnalyserNode[] = [];
  const connect = AudioNode.prototype.connect as (
    this: AudioNode,
    target: AudioNode | AudioParam,
    ...rest: number[]
  ) => AudioNode;

  AudioNode.prototype.connect = function (
    this: AudioNode,
    target: AudioNode | AudioParam,
    ...rest: number[]
  ) {
    const { context } = this;
    const isOutput =
      target === context.destination ||
      (typeof MediaStreamAudioDestinationNode !== "undefined" &&
        target instanceof MediaStreamAudioDestinationNode);
    if (isOutput) {
      const tap = context.createAnalyser();
      tap.fftSize = 8192;
      connect.call(this, tap);
      taps.push(tap);
    }
    return connect.call(this, target, ...rest);
  } as typeof AudioNode.prototype.connect;

  Object.assign(window, {
    /** The loudest pitch in hertz, or 0 when it is quiet. */
    speakerPitch: () => {
      let pitch = 0;
      let peak = -70;
      for (const tap of taps) {
        const levels = new Float32Array(tap.frequencyBinCount);
        tap.getFloatFrequencyData(levels);
        levels.forEach((level, index) => {
          if (level <= peak) return;
          peak = level;
          pitch = (index * tap.context.sampleRate) / tap.fftSize;
        });
      }
      return pitch;
    },
  });
};

/** An iPhone-sized Chromium whose microphone plays a known tone. */
export const startBrowser = async (directory: string, origin: string) => {
  const microphone = join(directory, "microphone.wav");
  await Bun.write(microphone, microphoneWav());

  const browser = await chromium.launch({
    args: [
      "--use-fake-ui-for-media-stream",
      "--use-fake-device-for-media-stream",
      `--use-file-for-fake-audio-capture=${microphone}`,
      "--autoplay-policy=user-gesture-required",
    ],
  });
  const contexts = new Set<BrowserContext>();

  return {
    /**
     * Opens the Mini App like Telegram does: launch data goes in the hash,
     * where the official script picks it up.
     */
    async open(path = "/", userId = OWNER) {
      const context = await browser.newContext({
        viewport: { width: 390, height: 844 },
        hasTouch: true,
        isMobile: true,
        ignoreHTTPSErrors: true,
        locale: "zh-CN",
        permissions: ["microphone", "clipboard-read", "clipboard-write"],
      });
      contexts.add(context);
      await context.addInitScript(tapSpeakers);
      const page = await context.newPage();
      const launch = new URLSearchParams({
        tgWebAppData: signInitData(userId, BOT_TOKEN),
        tgWebAppVersion: "9.6",
        tgWebAppPlatform: "ios",
      });
      await page.goto(`${origin}${path}#${launch}`);
      return page;
    },
    async close(page: Page) {
      contexts.delete(page.context());
      await page.context().close();
    },
    async screenshots(prefix: string) {
      let index = 0;
      for (const context of contexts)
        for (const page of context.pages())
          await page
            .screenshot({ path: `${prefix}-page-${index++}.png` })
            .catch(() => {});
    },
    stop: () => browser.close(),
  };
};

/** Waits until the page's loudspeaker plays this pitch. */
export const hears = (page: Page, frequency: number, timeoutMs = 20_000) =>
  until(
    `页面听到 ${frequency} Hz`,
    async () => {
      const pitch = await speakerPitch(page);
      return Math.abs(pitch - frequency) < 20;
    },
    timeoutMs,
  );

export const speakerPitch = (page: Page) =>
  page.evaluate(() =>
    (window as unknown as { speakerPitch: () => number }).speakerPitch(),
  );

import { expect, test } from "bun:test";
import { randomUUID } from "node:crypto";
import { defaultTiming } from "@server/calls/service";
import { eventually, frameOf, startHarness } from "@server/testing/harness";

const CALLS = 8;
const FRAMES = 150;
const FRAME_MS = 20;

/**
 * The reason the server can be TypeScript: forwarding must add no audible
 * delay. Eight simultaneous calls are far more than one owner can have.
 */
test("forwards sound without audible delay", async () => {
  const app = await startHarness({ timing: defaultTiming });
  const delays: number[] = [];

  const talk = async () => {
    const phone = await app.phone();
    const page = app.page();
    await page.connect();
    await eventually(() => page.of("ready").length);
    const id = randomUUID();
    await page.request("POST", "/calls", {
      id,
      phoneId: phone.id,
      number: "10086",
    });
    page.send({ type: "call.join", id });
    const { call } = await eventually(() => phone.executed[0]);
    if (!call) throw new Error("dial without call");
    const media = await phone.openMedia(call);
    await eventually(() => media.controls.length);
    media.status("answer_ok");
    media.status("active");
    await eventually(() => page.call(id)?.phase === "active");

    const sentAt: number[] = [];
    let received = 0;
    const arrivals = setInterval(() => {
      for (; received < page.frames.length; received++)
        delays.push(performance.now() - (sentAt[received] ?? 0));
    }, 1);

    for (let index = 0; index < FRAMES; index++) {
      sentAt.push(performance.now());
      media.play(frameOf(index + 1));
      page.speak(frameOf(index + 1));
      await Bun.sleep(FRAME_MS);
    }
    await eventually(
      () => page.frames.length === FRAMES && media.frames.length === FRAMES,
    );
    await Bun.sleep(5);
    clearInterval(arrivals);
  };

  await Promise.all(Array.from({ length: CALLS }, talk));
  await app.stop();

  delays.sort((a, b) => a - b);
  expect(delays).toHaveLength(CALLS * FRAMES);
  expect(delays[Math.floor(delays.length * 0.99)]).toBeLessThan(FRAME_MS);
}, 15_000);

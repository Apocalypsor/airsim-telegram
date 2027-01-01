import { expect, test } from "bun:test";
import { FRAME_BYTES } from "@page/modules/calls/audio/format";
import { Framer } from "@page/modules/calls/audio/framer";

test("completes a 320-byte frame every 160 samples", () => {
  const framer = new Framer();
  const completed: number[] = [];
  for (let i = 0; i < 480; i++) if (framer.push(0)) completed.push(i);

  expect(completed).toEqual([159, 319, 479]);
  expect(framer.frame.byteLength).toBe(FRAME_BYTES);
});

test("keeps the order, writes little-endian and clips loud samples", () => {
  const framer = new Framer();
  framer.push(0.5);
  framer.push(2);
  framer.push(-2);
  for (let i = 3; i < 160; i++) framer.push(0);

  const view = new DataView(framer.frame.buffer);
  expect(view.getInt16(0, true)).toBe(16384);
  expect(view.getInt16(2, true)).toBe(32767);
  expect(view.getInt16(4, true)).toBe(-32767);
  expect(view.getInt16(6, true)).toBe(0);
});

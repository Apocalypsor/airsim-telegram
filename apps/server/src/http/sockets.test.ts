import { afterEach, expect, test } from "bun:test";
import {
  eventually,
  type Harness,
  startHarness,
} from "@server/testing/harness";
import { opened } from "@server/testing/phone";

let app: Harness;

afterEach(() => app.stop());

test("nothing a stranger sends can stop the server", async () => {
  app = await startHarness();
  const url = `${app.origin.replace("http", "ws")}/api/ws`;

  for (const frame of [
    '{"type":"auth","initData":[1]}',
    '{"type":"auth","initData":{"hash":"00"}}',
    '{"type":"auth","initData":null}',
    '{"type":{}}',
    "null",
    "[]",
    "{",
  ]) {
    const socket = new WebSocket(url);
    const closed = Promise.withResolvers<number>();
    socket.onclose = ({ code }) => closed.resolve(code);
    await opened(socket);
    socket.send(frame);
    expect(await closed.promise).toBe(4401);
  }

  const undecodable = `${app.origin}/v2/devices/%E0%A4%A/commands/connect`;
  expect((await fetch(undecodable)).status).toBe(404);
  expect((await fetch(`${app.origin}/healthz`)).status).toBe(200);
});

test("drops a peer that vanished without closing its connection", async () => {
  app = await startHarness({ liveness: { pingMs: 20, silenceMs: 200 } });
  const phone = await app.phone();
  const { hostname, port } = new URL(app.origin);

  let closed = false;
  // Takes everything and answers nothing, not even a ping.
  const vanished = await Bun.connect({
    hostname,
    port: Number(port),
    socket: {
      data() {},
      close() {
        closed = true;
      },
    },
  });
  vanished.write(
    [
      `GET /v2/devices/${phone.id}/commands/connect HTTP/1.1`,
      `Host: ${hostname}`,
      "Connection: Upgrade",
      "Upgrade: websocket",
      "Sec-WebSocket-Version: 13",
      "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==",
      `Authorization: Bearer ${phone.secret}`,
      "",
      "",
    ].join("\r\n"),
  );
  await eventually(() => closed);

  // One that answers pings stays, however little it has to say.
  const page = app.page();
  await page.connect();
  await Bun.sleep(400);
  expect(page.closeCode).toBe(0);
});

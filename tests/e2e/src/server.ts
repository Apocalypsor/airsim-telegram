import { mkdirSync, openSync } from "node:fs";
import { join, resolve } from "node:path";
import { $, type Subprocess } from "bun";
import { until } from "./until";

export const OWNER = 1001;
export const BOT_TOKEN = "42:e2e";

const root = resolve(import.meta.dir, "../../..");
const CONTAINER = "airsim-telegram-e2e";

interface Options {
  directory: string;
  publicUrl: string;
  telegramUrl: string;
}

/**
 * Runs the real server with production timing: the image in `E2E_IMAGE`, or
 * the working tree when it is not set.
 */
export const startServer = async (options: Options) => {
  const image = process.env.E2E_IMAGE;
  const server = image
    ? await runImage(image, options)
    : await runSource(options);
  await until("服务端启动", () => healthy(server.port()));
  return {
    ...server,
    async restart() {
      await server.restart();
      await until("服务端重新启动", () => healthy(server.port()));
    },
  };
};

const runSource = async ({ directory, publicUrl, telegramUrl }: Options) => {
  const port = await freePort();
  // One file for every start, so that a restart does not erase the log.
  const output = openSync(join(directory, "server.log"), "a");
  const launch = (): Subprocess =>
    Bun.spawn(["bun", "apps/server/src/index.ts"], {
      cwd: root,
      env: {
        ...process.env,
        TELEGRAM_BOT_TOKEN: BOT_TOKEN,
        TELEGRAM_OWNER_ID: String(OWNER),
        TELEGRAM_API_URL: telegramUrl,
        PUBLIC_URL: publicUrl,
        PORT: String(port),
        DATA_DIR: join(directory, "data"),
      },
      stdout: output,
      stderr: output,
    });
  let child = launch();
  const stop = async () => {
    child.kill();
    await child.exited;
  };

  return {
    port: () => port,
    async restart() {
      await stop();
      child = launch();
    },
    stop,
  };
};

const runImage = async (
  image: string,
  { directory, publicUrl, telegramUrl }: Options,
) => {
  const telegram = new URL(telegramUrl);
  telegram.hostname = "host.docker.internal";
  const port = await freePort();
  mkdirSync(directory, { recursive: true });

  // Docker on a Mac already knows the host; there this would name its VM.
  const host =
    process.platform === "linux"
      ? ["--add-host", "host.docker.internal:host-gateway"]
      : [];

  await $`docker rm -f ${CONTAINER}`.quiet().nothrow();
  await $`docker run -d --name ${CONTAINER} ${host} -p 127.0.0.1:${port}:8787 -e TELEGRAM_BOT_TOKEN=${BOT_TOKEN} -e TELEGRAM_OWNER_ID=${OWNER} -e TELEGRAM_API_URL=${telegram.origin} -e PUBLIC_URL=${publicUrl} ${image}`.quiet();

  return {
    port: () => port,
    async restart() {
      await $`docker restart ${CONTAINER}`.quiet();
    },
    async stop() {
      const logs = await $`docker logs ${CONTAINER}`.quiet().nothrow();
      await Bun.write(
        join(directory, "server.log"),
        `${logs.stdout}${logs.stderr}`,
      );
      await $`docker rm -f ${CONTAINER}`.quiet().nothrow();
    },
  };
};

const healthy = (port: number) =>
  fetch(`http://127.0.0.1:${port}/healthz`).then(
    (response) => response.ok,
    () => false,
  );

const freePort = async () => {
  const probe = Bun.listen({
    hostname: "127.0.0.1",
    port: 0,
    socket: { data() {} },
  });
  const { port } = probe;
  probe.stop(true);
  return port;
};

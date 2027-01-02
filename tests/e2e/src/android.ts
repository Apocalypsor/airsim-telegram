import { existsSync, mkdirSync, rmSync } from "node:fs";
import { join } from "node:path";
import { $, type Subprocess } from "bun";
import { until } from "./until";

const PACKAGE = "moe.dov.telesim";
const IMAGE = `system-images;android-35;google_apis;${process.arch === "arm64" ? "arm64-v8a" : "x86_64"}`;
const PORT = 5584;

const sdk =
  process.env.ANDROID_SDK_ROOT ??
  process.env.ANDROID_HOME ??
  "/opt/homebrew/share/android-commandlinetools";

interface Node {
  text: string;
  description: string;
  x: number;
  y: number;
}

/**
 * Uses the emulator named by `E2E_SERIAL`, or boots a disposable one that never
 * touches the developer's own virtual devices.
 */
export const startEmulator = async (directory: string) => {
  const serial = process.env.E2E_SERIAL;
  if (serial) return { serial, stop: async () => {} };

  const home = join(directory, "avd");
  rmSync(home, { recursive: true, force: true });
  mkdirSync(home, { recursive: true });
  const env = {
    ...process.env,
    ANDROID_SDK_ROOT: sdk,
    ANDROID_AVD_HOME: home,
  };

  await $`echo no | ${sdk}/cmdline-tools/latest/bin/avdmanager create avd -n e2e -k ${IMAGE} -d pixel_6`
    .env(env)
    .quiet();
  const emulator: Subprocess = Bun.spawn(
    [
      `${sdk}/emulator/emulator`,
      ...["-avd", "e2e", "-port", String(PORT)],
      ...["-no-window", "-no-audio", "-no-boot-anim", "-no-snapshot"],
      ...["-gpu", "swiftshader_indirect", "-no-metrics"],
    ],
    {
      env,
      stdout: Bun.file(join(directory, "emulator.log")),
      stderr: "ignore",
    },
  );

  return {
    serial: `emulator-${PORT}`,
    async stop() {
      emulator.kill();
      await emulator.exited;
      rmSync(home, { recursive: true, force: true });
    },
  };
};

/** The phone under test, driven the way a person and a carrier would. */
export class Android {
  constructor(private readonly serial: string) {}

  /** Boots, trusts our certificate authority and installs the app. */
  async prepare(options: {
    apk: string;
    ca: string;
    ports: Record<number, number>;
  }) {
    if (!existsSync(options.apk))
      throw new Error(
        `找不到 APK：${options.apk}，先运行 apps/android/build.sh`,
      );

    await this.adb("wait-for-device");
    await until(
      "Android 启动",
      async () => (await this.shell("getprop sys.boot_completed")) === "1",
      240_000,
    );
    await until(
      "SIM 卡就绪",
      async () =>
        (await this.shell("getprop gsm.sim.state")).includes("LOADED"),
      120_000,
    );
    await this.adb("root");
    await this.adb("wait-for-device");

    // On a slow machine the launcher stops responding, and the dialog about it covers our app.
    await this.shell("settings put global hide_error_dialogs 1");
    await this.shell("am force-stop com.google.android.apps.nexuslauncher");

    // Debug builds trust certificates a user installed; this is where they go.
    const hash = (
      await $`openssl x509 -subject_hash_old -noout -in ${options.ca}`.text()
    ).trim();
    const store = "/data/misc/user/0/cacerts-added";
    await this.shell(`mkdir -p ${store}`);
    await this.adb("push", options.ca, `${store}/${hash}.0`);
    await this.shell(
      `chown -R system:system ${store}; chmod 755 ${store}; chmod 644 ${store}/${hash}.0; restorecon -R ${store}`,
    );

    await this.adb("uninstall", PACKAGE).catch(() => {});
    await this.adb("install", "-g", options.apk);
    await this.shell(
      `cmd role add-role-holder --user 0 android.app.role.DIALER ${PACKAGE}`,
    );
    await this.shell("settings put global window_animation_scale 0");
    await this.shell("settings put global transition_animation_scale 0");
    await this.shell("settings put global animator_duration_scale 0");
    for (const [device, host] of Object.entries(options.ports))
      await this.forward(Number(device), host);
  }

  /** Makes a port of this computer reachable as `localhost` on the phone. */
  async forward(device: number, host: number) {
    await this.adb("reverse", `tcp:${device}`, `tcp:${host}`);
  }

  async unforward(device: number) {
    await this.adb("reverse", "--remove", `tcp:${device}`);
  }

  async open(url: string) {
    await this.shell(
      `am start -W -a android.intent.action.VIEW -d '${url}' ${PACKAGE}`,
    );
  }

  // The carrier

  async carrierCalls(number: string) {
    await this.adb("emu", "gsm", "call", number);
  }

  async carrierHangsUp(number: string) {
    await this.adb("emu", "gsm", "cancel", number);
  }

  async carrierSms(number: string, text: string) {
    await this.adb("emu", "sms", "send", number, text);
  }

  // The person holding the phone

  async pressEndCall() {
    await this.shell("input keyevent KEYCODE_ENDCALL");
  }

  /** `idle`, `ringing` or `busy`, as the modem sees it. */
  async callState() {
    const dump = await this.shell("dumpsys telephony.registry");
    const state = /mCallState=(\d)/.exec(dump)?.[1];
    return state === "0" ? "idle" : state === "1" ? "ringing" : "busy";
  }

  async sentSms() {
    return this.shell(
      "content query --uri content://sms/sent --projection address:body",
    );
  }

  // The screen

  /** Taps the element with exactly this text or description. */
  async tap(label: string) {
    const node = await until(`屏幕上出现“${label}”`, async () =>
      (await this.nodes()).find(
        ({ text, description }) => description === label || text === label,
      ),
    );
    await this.shell(`input tap ${node.x} ${node.y}`);
  }

  /** Scrolls down until an element contains this text, and taps it. */
  async scrollTo(label: string) {
    const node = await until(`翻到“${label}”`, async () => {
      const found = await this.find(label);
      if (!found) await this.shell("input swipe 540 1600 540 900 300");
      return found;
    });
    await this.shell(`input tap ${node.x} ${node.y}`);
  }

  /** Types into the field with this description. ASCII only. */
  async fill(field: string, text: string) {
    await this.tap(field);
    await this.shell(`input text '${text}'`);
  }

  /** The first element that contains this text. */
  async find(label: string) {
    const nodes = await this.nodes();
    return nodes.find(
      ({ text, description }) =>
        text.includes(label) || description.includes(label),
    );
  }

  async screenshot(path: string) {
    const image =
      await $`${sdk}/platform-tools/adb -s ${this.serial} exec-out screencap -p`
        .quiet()
        .arrayBuffer();
    await Bun.write(path, image);
  }

  /** What Android and the app logged, and why the app's process ever ended. */
  async log() {
    const files = `/data/data/${PACKAGE}/files`;
    return Promise.all([
      this.shell(`dumpsys activity exit-info ${PACKAGE}`),
      this.shell(`cat ${files}/telesim-debug*.log`),
      this.adb("logcat", "-d", "-b", "main,system,crash,events"),
    ]).then((parts) => parts.join("\n\n"));
  }

  private async nodes(): Promise<Node[]> {
    // The dump fails while the screen is still changing, and then leaves no file behind.
    const file = "/data/local/tmp/ui.xml";
    const xml = await this.shell(
      `rm -f ${file}; uiautomator dump ${file} >/dev/null; cat ${file}`,
    ).catch(() => "");

    return [...xml.matchAll(/<node [^>]*>/g)].map(([tag]) => {
      const read = (name: string) =>
        decodeEntities(new RegExp(` ${name}="([^"]*)"`).exec(tag)?.[1] ?? "");
      const [left = 0, top = 0, right = 0, bottom = 0] = [
        ...read("bounds").matchAll(/\d+/g),
      ].map(Number);
      return {
        text: read("text"),
        description: read("content-desc"),
        x: Math.round((left + right) / 2),
        y: Math.round((top + bottom) / 2),
      };
    });
  }

  async shell(command: string) {
    return this.adb("shell", command);
  }

  private async adb(...args: string[]) {
    const { stdout, stderr, exitCode } =
      await $`${sdk}/platform-tools/adb -s ${this.serial} ${args}`
        .quiet()
        .nothrow();
    if (exitCode !== 0)
      throw new Error(`adb ${args.join(" ")}\n${stderr}${stdout}`);
    return stdout.toString().replaceAll("\r", "").trim();
  }
}

const decodeEntities = (value: string) =>
  value
    .replace(/&#(\d+);/g, (_, code) => String.fromCodePoint(Number(code)))
    .replaceAll("&quot;", '"')
    .replaceAll("&lt;", "<")
    .replaceAll("&gt;", ">")
    .replaceAll("&apos;", "'")
    .replaceAll("&amp;", "&");

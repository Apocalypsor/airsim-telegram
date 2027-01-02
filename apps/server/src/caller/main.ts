import { resolve } from "node:path";
import { tl } from "@mtcute/bun";
import { findOwner, openAccount } from "@server/caller/account";
import { TelegramCall } from "@server/caller/call";
import { CallerName } from "@server/caller/name";
import type {
  CallerCommand,
  CallerReport,
  Trouble,
} from "@server/caller/protocol";
import { log, tag } from "@server/utils/log";

/** For a hang-up while Telegram is out of reach. */
const HANG_UP_MS = 1_500;

/** The process of the second account. Started by `callerProcess`. */
const main = async () => {
  const { telegram, ownerId, directory } = openAccount(process.env);
  await telegram.connect();
  const self = await telegram.getMe().catch((error) => {
    if (tl.RpcError.is(error) && error.code === tl.RpcError.UNAUTHORIZED)
      return null;
    throw error;
  });
  if (!self) return quit("login");

  await telegram.startUpdatesLoop();
  const owner = await findOwner(telegram, ownerId);
  if (!owner) return quit("owner");

  const name = new CallerName(
    telegram,
    resolve(directory, "caller-name.json"),
    { firstName: self.firstName, lastName: self.lastName ?? "" },
  );
  /** The call the server wants now; Telegram may still be setting it up. */
  let current: { id: string; call?: TelegramCall } | null = null;

  const ring = async ({
    id,
    firstName,
    lastName,
  }: Extract<CallerCommand, { type: "ring" }>) => {
    const ringing: NonNullable<typeof current> = { id };
    current = ringing;
    await name.show({ firstName, lastName });
    if (current !== ringing) return name.restore();

    ringing.call = new TelegramCall(telegram, owner, {
      ringing: () => report({ type: "ringing", id }),
      accepted: () => report({ type: "accepted", id }),
      audio: (frame) => report({ type: "audio", id, frame }),
      ended: (reason) => {
        if (current === ringing) current = null;
        name.restore();
        report({ type: "ended", id, reason });
      },
    });
    await ringing.call.requested.catch((error) => {
      log("caller_refused", { call: tag(id), reason: codeOf(error) });
      if (tl.RpcError.is(error, "USER_PRIVACY_RESTRICTED"))
        report({ type: "trouble", trouble: "privacy" });
    });
  };

  const hangUp = async () => {
    const call = current?.call;
    current = null;
    await call?.hangUp();
  };

  process.on("message", (command: CallerCommand) => {
    if (command.type === "ring") void ring(command);
    else if (command.id !== current?.id) return;
    else if (command.type === "audio")
      current.call?.play(command.frame)?.catch(() => {});
    else void hangUp();
  });
  // The server stopped or crashed: nobody may be left talking to silence.
  process.on("disconnect", () => {
    setTimeout(exit, HANG_UP_MS);
    void hangUp().finally(exit);
  });
  report({ type: "ready" });
};

const report = (message: CallerReport) => process.send?.(message);

const quit = (trouble: Trouble) => {
  report({ type: "trouble", trouble });
  // Lets the message leave first.
  setTimeout(exit, 100);
};

/** An ordinary exit makes the library abort with a screenful of noise. */
const exit = () => process.kill(process.pid, "SIGKILL");

/** Telegram's own code is safe to log; other errors can contain anything. */
const codeOf = (error: unknown) =>
  tl.RpcError.is(error) ? error.text : "other";

main().catch((error) => {
  log("caller_failed", { reason: codeOf(error) });
  exit();
});

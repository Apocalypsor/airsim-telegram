import { existsSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import type { TelegramClient } from "@mtcute/bun";

interface Name {
  firstName: string;
  lastName: string;
}

const MAX_LENGTH = 64;
/** The phone is already ringing at the other end, so a slow change is skipped. */
const PATIENCE_MS = 1_500;
/** Telegram limits how often a name may change; calls often come in a row. */
const RESTORE_MS = 5_000;

/**
 * The account takes the name of whoever is calling, because that is what the
 * iPhone shows while it rings. Meanwhile its own name is kept in a file, so
 * that a crash does not leave somebody's number on a public profile.
 */
export class CallerName {
  private timer?: Timer;
  /** One change at a time, so that a late one cannot undo a newer one. */
  private queue: Promise<unknown> = Promise.resolve();

  constructor(
    private readonly telegram: Pick<TelegramClient, "call">,
    private readonly file: string,
  ) {
    if (existsSync(file)) this.restore(0);
  }

  async show(name: Name) {
    clearTimeout(this.timer);
    const shown = this.enqueue(async () => {
      // Read each time, because the owner may have renamed the account.
      if (!existsSync(this.file))
        writeFileSync(this.file, JSON.stringify(await this.own()));
      await this.change(name);
    });
    // The call matters more than its title.
    await Promise.race([shown, Bun.sleep(PATIENCE_MS)]);
  }

  restore(delayMs = RESTORE_MS) {
    clearTimeout(this.timer);
    this.timer = setTimeout(
      () =>
        this.enqueue(async () => {
          if (!existsSync(this.file)) return;
          await this.change(JSON.parse(readFileSync(this.file, "utf8")));
          rmSync(this.file);
        }),
      delayMs,
    );
  }

  /** After a failure the file stays, so the next call or start tries again. */
  private enqueue(change: () => Promise<void>) {
    this.queue = this.queue.then(change).catch(() => {});
    return this.queue;
  }

  private async own(): Promise<Name> {
    const [self] = await this.telegram.call({
      _: "users.getUsers",
      id: [{ _: "inputUserSelf" }],
    });
    if (self?._ !== "user") throw new Error("the account has no profile");
    return { firstName: self.firstName ?? "", lastName: self.lastName ?? "" };
  }

  private change({ firstName, lastName }: Name) {
    return this.telegram.call({
      _: "account.updateProfile",
      firstName: firstName.slice(0, MAX_LENGTH),
      lastName: lastName.slice(0, MAX_LENGTH),
    });
  }
}

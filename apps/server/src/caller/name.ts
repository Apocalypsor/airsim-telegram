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
 * iPhone shows while it rings. Its own name is kept in a file, so that a crash
 * does not leave somebody's number on a public profile.
 */
export class CallerName {
  private timer?: Timer;

  constructor(
    private readonly telegram: Pick<TelegramClient, "call">,
    private readonly file: string,
    private readonly own: Name,
  ) {
    if (!existsSync(file)) return;
    this.own = JSON.parse(readFileSync(file, "utf8")) as Name;
    this.restore(0);
  }

  async show(name: Name) {
    clearTimeout(this.timer);
    this.timer = undefined;
    writeFileSync(this.file, JSON.stringify(this.own));
    await Promise.race([
      // The call matters more than its title.
      this.change(name).catch(() => {}),
      Bun.sleep(PATIENCE_MS),
    ]);
  }

  restore(delayMs = RESTORE_MS) {
    clearTimeout(this.timer);
    const timer = setTimeout(() => {
      this.change(this.own).then(
        () => {
          // Another call may have taken the name again.
          if (this.timer === timer) rmSync(this.file, { force: true });
        },
        // The file stays, so the next call or start tries again.
        () => {},
      );
    }, delayMs);
    this.timer = timer;
  }

  private change({ firstName, lastName }: Name) {
    return this.telegram.call({
      _: "account.updateProfile",
      firstName: firstName.slice(0, MAX_LENGTH),
      lastName: lastName.slice(0, MAX_LENGTH),
    });
  }
}

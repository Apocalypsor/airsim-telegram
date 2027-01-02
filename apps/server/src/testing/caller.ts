import type {
  CallerCommand,
  CallerReport,
  StartCaller,
} from "@server/caller/protocol";

/** Stands in for the process of the second account and the owner's iPhone. */
export class FakeCaller {
  readonly commands: CallerCommand[] = [];
  starts = 0;
  stopped = false;
  private report: (report: CallerReport) => void = () => {};

  /** Without a `greeting` the process never becomes ready. */
  constructor(private readonly greeting: CallerReport = { type: "ready" }) {}

  readonly start: StartCaller = (report) => {
    this.starts++;
    this.report = report;
    queueMicrotask(() => report(this.greeting));
    return {
      send: (command) => this.commands.push(command),
      stop: async () => {
        this.stopped = true;
      },
    };
  };

  tell(report: CallerReport) {
    this.report(report);
  }

  of<T extends CallerCommand["type"]>(type: T) {
    return this.commands.filter(
      (command): command is Extract<CallerCommand, { type: T }> =>
        command.type === type,
    );
  }
}

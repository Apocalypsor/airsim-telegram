export type MicrophoneProblem = "denied" | "missing" | "busy" | "unsupported";

export class MicrophoneError extends Error {
  constructor(readonly problem: MicrophoneProblem) {
    super(problem);
  }
}

/** Allowed, but only for a page that is loaded from now on. */
export class ReloadRequired extends Error {}

export const requestMicrophone = async () => {
  if (!navigator.mediaDevices?.getUserMedia)
    throw new MicrophoneError("unsupported");

  try {
    return await navigator.mediaDevices.getUserMedia({
      audio: {
        echoCancellation: true,
        noiseSuppression: true,
        autoGainControl: true,
        channelCount: 1,
      },
    });
  } catch (error) {
    const problem = problemOf(error);
    if (problem === "denied" && (await needsReload()))
      throw new ReloadRequired();
    throw new MicrophoneError(problem);
  }
};

/**
 * Telegram's web clients show this page in a frame, and a frame only gets a
 * permission when it loads. So right after the user allowed the microphone it
 * is still refused. If a reload did not help, something else is in the way.
 */
const needsReload = async () => {
  const [load] = performance.getEntriesByType("navigation");
  const reloaded = (load as PerformanceNavigationTiming)?.type === "reload";
  if (window.parent === window || reloaded) return false;

  const status = await navigator.permissions
    ?.query({ name: "microphone" })
    .catch(() => null);
  return status?.state === "granted";
};

const problemOf = (error: unknown): MicrophoneProblem => {
  const name = error instanceof DOMException ? error.name : "";
  if (name === "NotAllowedError" || name === "SecurityError") return "denied";
  if (name === "NotFoundError" || name === "OverconstrainedError")
    return "missing";
  return "busy";
};

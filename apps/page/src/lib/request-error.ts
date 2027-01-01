/** A failed request, with a message that can be shown as it is. */
export class RequestError extends Error {
  constructor(
    message: string,
    readonly status: number,
    /** The server refused it, so it certainly had no effect. */
    readonly refused: boolean,
  ) {
    super(message);
  }
}

/** True when nobody can say whether the request took effect. */
export const isUncertain = (error: unknown) =>
  !(error instanceof RequestError) || !error.refused;

export const isUnauthorized = (error: unknown) =>
  error instanceof RequestError && error.status === 401;

/** The server answered that there is no such thing. */
export const isMissing = (error: unknown) =>
  error instanceof RequestError && error.refused && error.status === 404;

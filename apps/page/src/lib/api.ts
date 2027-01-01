import { treaty } from "@elysiajs/eden";
import { telegram } from "@page/lib/telegram";
import type { AppApi } from "@server/http/app";

interface ErrorBody {
  code: string;
  message: string;
}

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

export const api = treaty<AppApi>(window.location.origin, {
  parseDate: false,
  headers: { authorization: `tma ${telegram.initData}` },
}).api;

export const unwrap = <T>({
  data,
  error,
}: {
  data: T;
  error: { status: unknown; value: unknown } | null;
}): NonNullable<T> => {
  if (error) {
    // Eden reports an unreachable server as a 503 without our error body.
    const status = Number(error.status);
    const known = isErrorBody(error.value);
    throw new RequestError(
      known ? (error.value as ErrorBody).message : "连不上服务器，请检查网络",
      status,
      known && status < 500,
    );
  }

  return data as NonNullable<T>;
};

/** True when nobody can say whether the request took effect. */
export const isUncertain = (error: unknown) =>
  !(error instanceof RequestError) || !error.refused;

export const isUnauthorized = (error: unknown) =>
  error instanceof RequestError && error.status === 401;

const isErrorBody = (value: unknown): value is ErrorBody =>
  typeof value === "object" &&
  value !== null &&
  "code" in value &&
  "message" in value &&
  typeof value.message === "string";

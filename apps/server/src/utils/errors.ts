/** An expected failure. `message` is shown to the user as is. */
export class AppError extends Error {
  constructor(
    /** Listed one by one: a plain number would erase the page's Eden types. */
    readonly status: 401 | 404 | 409 | 422 | 429,
    readonly code: string,
    message: string,
  ) {
    super(message);
  }
}

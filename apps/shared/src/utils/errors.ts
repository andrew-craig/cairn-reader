/**
 * Thrown when a request could not be completed because the server was
 * unreachable (network failure, timeout, or a malformed/unparseable body) —
 * as opposed to a definitive rejection (4xx).
 *
 * Distinguishing the two matters: callers must not treat "couldn't reach the
 * server" the same as "server said no" (e.g. by logging the user out).
 */
export class NetworkError extends Error {
  constructor(message: string = 'Unable to reach the server. Please try again later.') {
    super(message);
    this.name = 'NetworkError';
    Object.setPrototypeOf(this, NetworkError.prototype);
  }
}

/**
 * Thrown when the server responded with a definitive non-2xx status, as
 * opposed to NetworkError's "couldn't reach the server at all". Carries the
 * HTTP status so callers can tell a rejection (4xx) apart from a server
 * failure (5xx) without parsing the message text.
 */
export class HttpError extends Error {
  readonly status: number;

  constructor(status: number, message: string) {
    super(message);
    this.name = 'HttpError';
    this.status = status;
    Object.setPrototypeOf(this, HttpError.prototype);
  }
}

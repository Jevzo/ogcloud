import { ApiError } from "@ogcloud/api-client";
import { TokenRequestFailed } from "@ogcloud/auth";

/** The answers the dashboard tells apart; every other one is reported in the API's own words. */
export const HttpStatus = {
  BAD_REQUEST: 400,
  UNAUTHORIZED: 401,
  FORBIDDEN: 403,
  NOT_FOUND: 404,
  CONFLICT: 409,
  TOO_MANY_REQUESTS: 429,
  SERVER_ERROR: 500,
} as const;

/** No answer came at all: this device is offline, or nothing answers at the API's address. */
export class Unreachable extends Error {
  constructor(call: string, options?: ErrorOptions) {
    super(`${call} got no answer`, options);
    this.name = "Unreachable";
  }
}

/** Modrinth, which the browser reads itself (D-0268), refused or gave no answer. */
export class ModrinthUnavailable extends Error {
  constructor(cause: unknown) {
    super("Modrinth did not answer", { cause });
    this.name = "ModrinthUnavailable";
  }
}

/** The browser's fetch, whose own words for a lost connection differ per browser and say little. */
export async function send(url: string, init: RequestInit): Promise<Response> {
  try {
    return await fetch(url, init);
  } catch (error) {
    if (error instanceof DOMException && error.name === "AbortError")
      throw error;
    throw new Unreachable(`${init.method ?? "GET"} ${url}`, { cause: error });
  }
}

/** The status an API call or its token renewal answered with, or none for a failure that never got an answer. */
export function statusOf(error: unknown): number | undefined {
  return error instanceof ApiError || error instanceof TokenRequestFailed
    ? error.status
    : undefined;
}

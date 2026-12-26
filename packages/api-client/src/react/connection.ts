import { createContext, useContext } from "react";
import { ApiError, type Call, request } from "../request.ts";

const UNAUTHORIZED = 401;

/**
 * How the dashboard reaches the API: its origin, and an access token that is fresh whenever it is read; without one
 * the calls are anonymous, as a fresh install's first-owner setup is.
 */
export interface ApiConnection {
  readonly origin?: string;
  readonly accessToken?: () => Promise<string>;
  /** Told which token the API turned down, so that the next one read is new. */
  readonly refused?: (token: string) => void;
  /** In place of the browser's own, e.g. to tell a lost connection apart. */
  readonly fetch?: Call["fetch"];
}

type CallOptions = Pick<Call, "origin" | "token" | "fetch">;

/** Where and as whom a call on this connection goes, as the generated functions take it. */
async function callOptions(connection: ApiConnection): Promise<CallOptions> {
  const token = await connection.accessToken?.();
  return {
    ...(connection.origin === undefined ? {} : { origin: connection.origin }),
    ...(token === undefined ? {} : { token }),
    ...(connection.fetch === undefined ? {} : { fetch: connection.fetch }),
  };
}

/**
 * Runs [call] with the connection's token. One the API turns down for it goes out once more with a new token, whatever
 * it does: a 401 means that nothing was done.
 */
export async function withToken<T>(
  connection: ApiConnection,
  call: (options: CallOptions) => Promise<T>,
): Promise<T> {
  const options = await callOptions(connection);
  try {
    return await call(options);
  } catch (error) {
    if (
      !(error instanceof ApiError) ||
      error.status !== UNAUTHORIZED ||
      options.token === undefined ||
      connection.refused === undefined
    ) {
      throw error;
    }
    connection.refused(options.token);
  }
  return call(await callOptions(connection));
}

export const ApiConnectionContext = createContext<ApiConnection | null>(null);

/** orval's mutator for the TanStack Query hooks: each call carries the connection's token, when it has one. */
export function useApiRequest(): <T>(path: string, call: Call) => Promise<T> {
  const connection = useContext(ApiConnectionContext);
  if (connection === null) {
    throw new Error("The API hooks need an ApiConnectionContext provider");
  }
  return <T>(path: string, call: Call) =>
    withToken(connection, (options) =>
      request<T>(path, { ...call, ...options }),
    );
}

import { SignInRequired, TokenRequestFailed, Unreachable } from "./errors.ts";
import type { Login } from "./login.ts";

/**
 * What the desktop app gives the pages in its windows (D-0316). Apps and networks of different versions meet here, so
 * methods are only ever added. A call that fails rejects with a [DesktopRefusal].
 */
export interface DesktopBridge {
  accessToken(): Promise<string>;
  forgetAccessToken(refused?: string): Promise<void>;
  /** Signs in through the system's browser; settles once somebody has, which takes minutes. */
  signIn(): Promise<void>;
  signOut(): Promise<void>;
  /** Closes this page's window without asking. */
  close(): Promise<void>;
  /**
   * Has the page asked before its window closes. A guard that answers true keeps the window open, and then asks somebody
   * itself. Gives back what ends the guard.
   */
  guardClose(guard: () => boolean): () => void;
  /** Has the page go to one of its own, such as `/groups/lobby`, when a notification is clicked. Gives back what ends it. */
  onVisit(visitor: (page: string) => void): () => void;
  /** Shows the networks this app knows. */
  showNetworks(): Promise<void>;
}

/** Why the app refused, as it crosses from Rust; a newer app may name a kind this page does not know. */
export interface DesktopRefusal {
  kind: string;
  message: string;
  /** The network's endpoint and its answer, for `failed` and `unreachable`. */
  path?: string;
  status?: number;
}

declare global {
  interface Window {
    ogcloudDesktop?: DesktopBridge;
  }
}

/** Something only the desktop app runs into, such as a browser that does not open. */
export class DesktopFailure extends Error {
  readonly kind: string;

  constructor({ kind, message }: DesktopRefusal) {
    super(message);
    this.name = "DesktopFailure";
    this.kind = kind;
  }
}

/** The login of the desktop app around this page: the app holds the refresh token, the page gets access tokens only. */
export class DesktopLogin implements Login {
  private readonly bridge: DesktopBridge;
  private readonly origin: string;
  private forgetting = Promise.resolve();

  constructor(bridge: DesktopBridge, origin: string) {
    this.bridge = bridge;
    this.origin = origin;
  }

  async accessToken(): Promise<string> {
    await this.forgetting;
    return understood(this.bridge.accessToken());
  }

  forgetAccessToken(refused?: string): void {
    this.forgetting = this.bridge
      .forgetAccessToken(refused)
      .catch((error: unknown) =>
        console.warn("The app kept its access token", error),
      );
  }

  async beginSignIn(returnTo: string): Promise<URL> {
    await understood(this.bridge.signIn());
    return new URL(returnTo, this.origin);
  }

  async signOut(): Promise<URL> {
    await understood(this.bridge.signOut());
    return new URL(this.origin);
  }
}

async function understood<T>(call: Promise<T>): Promise<T> {
  try {
    return await call;
  } catch (refusal) {
    throw isDesktopRefusal(refusal) ? errorOf(refusal) : refusal;
  }
}

function errorOf(refusal: DesktopRefusal): Error {
  const { kind, message, path = "The network", status } = refusal;
  if (kind === "signInRequired") return new SignInRequired(message);
  if (kind === "unreachable") return new Unreachable(path);
  if (kind === "failed" && status !== undefined)
    return new TokenRequestFailed(path, status);
  return new DesktopFailure(refusal);
}

export function isDesktopRefusal(value: unknown): value is DesktopRefusal {
  if (typeof value !== "object" || value === null) return false;
  const refusal = value as Record<string, unknown>;
  return (
    typeof refusal.kind === "string" && typeof refusal.message === "string"
  );
}

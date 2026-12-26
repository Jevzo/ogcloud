import { loginState, setupStatus } from "@ogcloud/api-client";
import type { ApiConnection } from "@ogcloud/api-client/react";
import {
  AuthSession,
  browserDependencies,
  DesktopFailure,
  DesktopLogin,
  type Login,
  SignInRequired,
} from "@ogcloud/auth";
import { onlineManager, QueryCache, QueryClient } from "@tanstack/react-query";
import { HttpStatus, send, statusOf } from "./http.ts";

/** The dashboard's OAuth client (D-0012). */
export const WEB_CLIENT = "ogcloud-web";
const CALLBACK_PATH = "/auth/callback";
// The login chain's logout, posted with the login pages' CSRF token (D-0227).
const LOGOUT_PATH = "/login/logout";
const STALE_MS = 15_000;
const RETRIES = 2;

/** The desktop app's login when this page is shown in one of its windows (D-0316), and else this browser's own. */
export function createLogin(): Login {
  const { ogcloudDesktop, location } = window;
  if (ogcloudDesktop !== undefined)
    return new DesktopLogin(ogcloudDesktop, location.origin);
  const session = createSession();
  // Another tab signed out: this one reloads, finds no login and asks to sign in, rather than show the pages on.
  session.onSignOutElsewhere(() => location.reload());
  return session;
}

/** The dashboard's login with the API's authorization server, on this same origin (D-0098, D-0212). */
export function createSession(
  origin: string = window.location.origin,
): AuthSession {
  return new AuthSession(
    {
      origin,
      clientId: WEB_CLIENT,
      redirectUri: `${origin}${CALLBACK_PATH}`,
      postLogoutRedirectUri: origin,
    },
    {
      ...browserDependencies(),
      fetch: send,
      endLoginSession: () => endLoginSession(origin),
    },
  );
}

/** Ends the API's login session in this browser, so signing out needs no ID token (D-0227). */
async function endLoginSession(origin: string): Promise<void> {
  const { csrf } = (await loginState({ origin, fetch: send })).data;
  const response = await send(`${origin}${LOGOUT_PATH}`, {
    method: "POST",
    headers: { [csrf.headerName]: csrf.token },
  });
  if (!response.ok) {
    throw new Error(`${LOGOUT_PATH} answered ${response.status}`);
  }
}

/** A fresh install's setup (T-0710), open before anyone can sign in. */
const SETUP_PATH = "/setup";

export { CALLBACK_PATH, SETUP_PATH };

/**
 * Before the first owner exists nobody can sign in, so a fresh install's visitor sets it up instead (D-0094); otherwise
 * the browser signs in and comes back. The desktop app's page waits for a click, since another program would pop up.
 */
export async function signInOrSetUp(
  login: Login,
  toSetup: () => void,
): Promise<void> {
  const pending = await setupStatus({ fetch: send }).then(
    (status) => status.data.pending,
    (error: unknown) => {
      // Without an answer the sign-in page is the better guess: it explains an API that is down.
      console.error("Could not tell whether this install is set up", error);
      return false;
    },
  );
  if (pending) toSetup();
  else if (!(login instanceof DesktopLogin)) await signIn(login);
}

/** Signs in and comes back to where the page was; after a failed callback that is home, not the callback again. */
export function signIn(login: Login, goOn?: GoOn): Promise<void> {
  const { pathname, search } = window.location;
  return signInFor(
    login,
    pathname === CALLBACK_PATH ? "/" : `${pathname}${search}`,
    goOn,
  );
}

type GoOn = (next: URL) => void;

export async function signInFor(
  login: Login,
  returnTo: string,
  goOn: GoOn = (next) => window.location.assign(next),
): Promise<void> {
  try {
    goOn(await login.beginSignIn(returnTo));
  } catch (error) {
    // Somebody pressed the button again meanwhile: that newer sign-in ends this one's wait and takes the page on.
    if (!(error instanceof DesktopFailure && error.kind === "replaced"))
      throw error;
  }
}

/** Asks again after another tab's answer arrived here; the login session exists by now, so it returns at once. */
export async function repeatSignIn(
  session: AuthSession,
  returnTo: string,
): Promise<void> {
  window.location.assign(await session.beginSignIn(returnTo, true));
}

export function connectionFor(login: Login): ApiConnection {
  return {
    accessToken: () => login.accessToken(),
    refused: (token) => login.forgetAccessToken(token),
    fetch: send,
  };
}

/**
 * Queries retry only what can recover: client errors are not repeated, and a read that finds the login gone sends the
 * browser to sign in; an action says so instead (useFailureToast). Offline, everything fails at once: a held-back
 * action would run by itself later, and a held-back read would stay a skeleton.
 */
export function createQueryClient(onSignInRequired: () => void): QueryClient {
  return new QueryClient({
    queryCache: new QueryCache({
      onError: (error) => {
        if (error instanceof SignInRequired) onSignInRequired();
      },
    }),
    defaultOptions: {
      mutations: { networkMode: "always" },
      queries: {
        networkMode: "always",
        refetchOnReconnect: true,
        staleTime: STALE_MS,
        retry: (failures, error) => {
          if (error instanceof SignInRequired || !onlineManager.isOnline())
            return false;
          const status = statusOf(error);
          if (status !== undefined && status < HttpStatus.SERVER_ERROR)
            return false;
          return failures < RETRIES;
        },
      },
    },
  });
}

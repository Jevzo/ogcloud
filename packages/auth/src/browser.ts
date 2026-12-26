import type { AuthDependencies, SignOutChannel } from "./session.ts";
import { indexedDbLoginStore, sessionPendingStore } from "./stores.ts";

const LOCK = "ogcloud-auth-refresh";
const SIGN_OUTS = "ogcloud-auth-sign-out";
// Below the 30 seconds for which the API takes a refresh token again whose answer got lost (D-0312).
const PATIENCE_MS = 20_000;

/**
 * The browser's own implementations: IndexedDB, session storage, and a Web Lock and a BroadcastChannel shared by the
 * origin's tabs.
 */
export function browserDependencies(): AuthDependencies {
  return {
    fetch: (url, init) => fetch(url, init),
    now: () => Date.now(),
    crypto: globalThis.crypto,
    logins: indexedDbLoginStore(),
    pending: sessionPendingStore(),
    exclusively: (task) => navigator.locks.request(LOCK, task),
    giveUp: () => AbortSignal.timeout(PATIENCE_MS),
    signOuts: broadcastSignOuts(),
  };
}

function broadcastSignOuts(): SignOutChannel {
  const channel = new BroadcastChannel(SIGN_OUTS);
  return {
    announce: () => channel.postMessage(null),
    listen: (listener) => channel.addEventListener("message", listener),
  };
}

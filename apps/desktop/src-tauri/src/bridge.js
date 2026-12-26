// @ts-check
// Runs in a network's window before its page does, and gives the dashboard this app's login (D-0316).
(() => {
  /** @type {(command: string, input?: Record<string, unknown>) => Promise<any>} */
  const invoke = (command, input) =>
    // @ts-expect-error Tauri puts it there and has no type for it.
    window.__TAURI_INTERNALS__.invoke(command, input);

  /** @type {Set<() => boolean>} */
  const guards = new Set();
  /** @type {Set<(page: string) => void>} */
  const visitors = new Set();

  /** @type {import("@ogcloud/auth").DesktopBridge} */
  const bridge = {
    accessToken: () => invoke("access_token"),
    forgetAccessToken: (refused) => invoke("forget_access_token", { refused }),
    signIn: () => invoke("sign_in"),
    signOut: () => invoke("sign_out"),
    close: () => invoke("close_window"),
    guardClose: (guard) => {
      guards.add(guard);
      return () => {
        guards.delete(guard);
      };
    },
    onVisit: (visitor) => {
      visitors.add(visitor);
      return () => {
        visitors.delete(visitor);
      };
    },
    showNetworks: () => invoke("show_networks"),
  };
  window.ogcloudDesktop = Object.freeze(bridge);

  // src/windows.rs calls it as somebody closes the window; the first guard that keeps it open is the one that asks.
  Object.defineProperty(window, "ogcloudMayClose", {
    value: () => ![...guards].some((keepsOpen) => keepsOpen()),
  });

  // src/windows.rs calls it to show a page; a dashboard that is still loading, or knows no visits, is sent there.
  Object.defineProperty(window, "ogcloudVisit", {
    value: (/** @type {string} */ page) => {
      if (visitors.size === 0) window.location.assign(page);
      for (const visit of visitors) visit(page);
    },
  });
})();

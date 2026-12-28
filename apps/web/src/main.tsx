import "./styles.css";
import {
  type ApiConnection,
  ApiConnectionContext,
  getMeGetQueryKey,
} from "@ogcloud/api-client/react";
import { DesktopLogin, SignInRequired } from "@ogcloud/auth";
import { createI18n } from "@ogcloud/i18n";
import { renderApp } from "@ogcloud/ui";
import { type QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { RouterProvider } from "@tanstack/react-router";
import {
  connectionFor,
  createLogin,
  createQueryClient,
  SETUP_PATH,
  signInOrSetUp,
} from "./auth.ts";
import { localizeValidation } from "./form.tsx";
import { applyPreferences, readPreferences } from "./preferences.ts";
import { router } from "./router.tsx";
import { SessionContext } from "./session-context.ts";

const MOCK_CONNECTION: ApiConnection = { accessToken: async () => "mocks" };

// Vite replaces MODE at build time, so production builds drop the mocks and their chunk.
// Both stand in this file, since the bundler leaves out an import only by a constant of the same file.
const mocksMode = import.meta.env.MODE === "mocks";
const demoMode = import.meta.env.MODE === "demo";

/** The shell tells by the profile that the login has ended, so another read that finds out has the profile ask too. */
function tellShell(queries: QueryClient) {
  const queryKey = getMeGetQueryKey();
  if (!(queries.getQueryState(queryKey)?.error instanceof SignInRequired))
    void queries.invalidateQueries({ queryKey });
}

async function start() {
  applyPreferences(readPreferences());
  const session = mocksMode || demoMode ? null : createLogin();
  // Every read that finds the login gone asks, but only one sign-in goes out: each would replace the pending PKCE
  // state. Whoever stays to keep unsaved edits is not asked again by that page's reads; the next page's ask anew.
  let asked = false;
  router.subscribe("onBeforeLoad", ({ pathChanged }) => {
    if (pathChanged) asked = false;
  });
  // Its guards ask before unsaved edits are left, as with any other link.
  window.ogcloudDesktop?.onVisit((page) => router.history.push(page));
  const queryClient = createQueryClient(() => {
    if (session instanceof DesktopLogin) tellShell(queryClient);
    if (session === null || asked) return;
    asked = true;
    signInOrSetUp(session, () => {
      asked = false;
      void router.navigate({ to: SETUP_PATH });
    }).catch((error: unknown) => {
      asked = false;
      console.error("Could not send the browser to sign in", error);
    });
  });
  if (mocksMode) {
    const { startMocks } = await import("./mocks/browser.ts");
    await startMocks();
  }
  if (demoMode) {
    const { startDemo } = await import("./demo/start.ts");
    await startDemo(queryClient);
  }
  const i18n = createI18n();
  localizeValidation(i18n.getFixedT(null, "web"));
  renderApp(
    i18n,
    <QueryClientProvider client={queryClient}>
      <ApiConnectionContext.Provider
        value={session === null ? MOCK_CONNECTION : connectionFor(session)}
      >
        <SessionContext.Provider value={session}>
          <RouterProvider router={router} />
        </SessionContext.Provider>
      </ApiConnectionContext.Provider>
    </QueryClientProvider>,
  );
}

void start();

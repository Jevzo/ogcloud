import "./styles.css";
import {
  type ApiConnection,
  ApiConnectionContext,
} from "@ogcloud/api-client/react";
import { createI18n } from "@ogcloud/i18n";
import { UiProvider } from "@ogcloud/ui";
import { QueryClientProvider } from "@tanstack/react-query";
import { RouterProvider } from "@tanstack/react-router";
import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { I18nextProvider } from "react-i18next";
import {
  connectionFor,
  createQueryClient,
  createSession,
  SETUP_PATH,
  signInOrSetUp,
} from "./auth.ts";
import { localizeValidation } from "./form.tsx";
import { applyPreferences, readPreferences } from "./preferences.ts";
import { router } from "./router.tsx";
import { SessionContext } from "./session-context.ts";

const MOCK_CONNECTION: ApiConnection = { accessToken: async () => "mocks" };

// Vite replaces MODE at build time, so production builds drop the mocks and their chunk.
const mocksMode = import.meta.env.MODE === "mocks";

async function start(container: HTMLElement) {
  applyPreferences(readPreferences());
  const session = mocksMode ? null : createSession();
  // Another tab signed out: this one reloads, finds no login and asks to sign in, rather than show the pages on.
  session?.onSignOutElsewhere(() => window.location.reload());
  // Every read that finds the login gone asks, but only one sign-in goes out: each would replace the pending PKCE
  // state. Whoever stays to keep unsaved edits is not asked again by that page's reads; the next page's ask anew.
  let asked = false;
  router.subscribe("onBeforeLoad", ({ pathChanged }) => {
    if (pathChanged) asked = false;
  });
  const queryClient = createQueryClient(session, () => {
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
  const i18n = createI18n();
  localizeValidation(i18n.getFixedT(null, "web"));
  createRoot(container).render(
    <StrictMode>
      <I18nextProvider i18n={i18n}>
        <QueryClientProvider client={queryClient}>
          <ApiConnectionContext.Provider
            value={session === null ? MOCK_CONNECTION : connectionFor(session)}
          >
            <SessionContext.Provider value={session}>
              <UiProvider>
                <RouterProvider router={router} />
              </UiProvider>
            </SessionContext.Provider>
          </ApiConnectionContext.Provider>
        </QueryClientProvider>
      </I18nextProvider>
    </StrictMode>,
  );
}

const container = document.getElementById("root");
if (container === null) throw new Error("index.html has no #root");
void start(container);

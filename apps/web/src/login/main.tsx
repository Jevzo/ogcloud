import "../styles.css";
import { loginState, mfaSetup } from "@ogcloud/api-client";
import { createI18n } from "@ogcloud/i18n";
import { renderApp } from "@ogcloud/ui";
import { endLoginSession } from "../login-session.ts";
import { applyPreferences, readPreferences } from "../preferences.ts";
import { LoginApp, type LoginSource } from "./login-app.tsx";

const API: LoginSource = {
  state: async () => (await loginState()).data,
  totpSetup: async () => (await mfaSetup()).data,
  leave: () => endLoginSession(window.location.origin),
};

async function sourceFor(): Promise<LoginSource> {
  // Compared inline, so production builds drop the fixtures entirely.
  if (import.meta.env.MODE !== "mocks") return API;
  const { mockLoginSource } = await import("./mocks.ts");
  return mockLoginSource(new URLSearchParams(window.location.search));
}

async function start() {
  applyPreferences(readPreferences());
  renderApp(createI18n(), <LoginApp source={await sourceFor()} />);
}

void start();

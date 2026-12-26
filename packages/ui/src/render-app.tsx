import type { i18n as Texts } from "i18next";
import { type ReactNode, StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { I18nextProvider } from "react-i18next";
import { UiProvider } from "./provider.tsx";

/** Draws an app into index.html's #root, with its texts and what the kit needs around every page. */
export function renderApp(texts: Texts, app: ReactNode): void {
  const container = document.getElementById("root");
  if (container === null) throw new Error("index.html has no #root");
  createRoot(container).render(
    <StrictMode>
      <I18nextProvider i18n={texts}>
        <UiProvider>{app}</UiProvider>
      </I18nextProvider>
    </StrictMode>,
  );
}

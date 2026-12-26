import "./styles.css";
import { createI18n } from "@ogcloud/i18n";
import { UiProvider } from "@ogcloud/ui";
import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { I18nextProvider } from "react-i18next";
import { NetworksPage } from "./networks-page.tsx";

const container = document.getElementById("root");
if (container === null) throw new Error("index.html has no #root");

createRoot(container).render(
  <StrictMode>
    <I18nextProvider i18n={createI18n()}>
      <UiProvider>
        <NetworksPage />
      </UiProvider>
    </I18nextProvider>
  </StrictMode>,
);

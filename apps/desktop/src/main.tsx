import "./styles.css";
import { createI18n } from "@ogcloud/i18n";
import { renderApp } from "@ogcloud/ui";
import { EnteringPage } from "./entering-page.tsx";
import { NetworksPage } from "./networks-page.tsx";

// Named in src-tauri/src/windows.rs: a network's window starts on this page too, with the network's name.
const entering = new URLSearchParams(window.location.search).get("entering");

renderApp(
  createI18n(),
  entering === null ? <NetworksPage /> : <EnteringPage name={entering} />,
);

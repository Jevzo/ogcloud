import "./styles.css";
import { createI18n } from "@ogcloud/i18n";
import { renderApp } from "@ogcloud/ui";
import { NetworksPage } from "./networks-page.tsx";

renderApp(createI18n(), <NetworksPage />);

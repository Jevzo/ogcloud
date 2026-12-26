import { createI18n } from "@ogcloud/i18n";
import { renderApp } from "../src/index.ts";
import { Sheet } from "./sheet.tsx";
import "./sheet.css";

// The screenshot run picks the theme per page, as a user's setting would.
const params = new URLSearchParams(window.location.search);
const root = document.documentElement;
root.dataset.theme = params.get("theme") ?? "light";

renderApp(createI18n(), <Sheet />);

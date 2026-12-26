import desktop from "./locales/en/desktop.json" with { type: "json" };
import login from "./locales/en/login.json" with { type: "json" };
import ui from "./locales/en/ui.json" with { type: "json" };
import web from "./locales/en/web.json" with { type: "json" };

export const defaultLanguage = "en";
export const defaultNamespace = "web";

/** English is the source catalog; other languages are added as translations of it (D-0050). */
export const resources = {
  en: { desktop, login, ui, web },
} as const;

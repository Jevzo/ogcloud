import type { i18n } from "i18next";
import { create } from "./create.ts";
import { defaultNamespace, resources } from "./resources.ts";

export { defaultLanguage } from "./create.ts";
export { permissionNodes } from "./generated/permission-nodes.ts";
export { defaultNamespace, resources } from "./resources.ts";

/** Creates an initialised i18next instance shared by the web, desktop and mobile apps. */
export function createI18n(language?: string): i18n {
  return create(resources, defaultNamespace, language);
}

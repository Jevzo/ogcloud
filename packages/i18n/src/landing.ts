import type { i18n } from "i18next";
import { create } from "./create.ts";
import landing from "./locales/en/landing.json" with { type: "json" };

/** The landing page's texts, apart from the apps' catalogs, which its visitors never need. */
export const landingResources = { en: { landing } } as const;

export function createLandingI18n(): i18n {
  return create(landingResources, "landing");
}

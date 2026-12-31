import type { i18n } from "i18next";
import { create } from "./create.ts";
import supportBot from "./locales/en/support-bot.json" with { type: "json" };

/** The texts of the support server's bot, which no app needs (D-0384). */
export const supportBotResources = {
  en: { "support-bot": supportBot },
} as const;

export function createSupportBotI18n(): i18n {
  return create(supportBotResources, "support-bot");
}

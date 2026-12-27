import { isDesktopRefusal } from "@ogcloud/auth";
import type { TFunction } from "i18next";

/** The refusals the app's own pages have words for, by their kind in src-tauri/src/refusal.rs. */
const WORDED = [
  "noAddress",
  "notSecure",
  "somethingElse",
  "knownAlready",
  "nameMissing",
  "nameTooLong",
  "unreachable",
  "failed",
  "gone",
] as const;

type Worded = (typeof WORDED)[number];

export function kindOf(error: unknown): Worded | undefined {
  if (!isDesktopRefusal(error)) return undefined;
  return WORDED.find((kind) => kind === error.kind);
}

/** Why something did not go through, in our words, or in the app's for what rarely happens. */
export function refusalOf(error: unknown, t: TFunction<"desktop">): string {
  const kind = kindOf(error);
  return kind === undefined
    ? t("refusals.other", { reason: technicalOf(error) })
    : t(`refusals.${kind}`);
}

export function technicalOf(error: unknown): string {
  return isDesktopRefusal(error) ? error.message : String(error);
}

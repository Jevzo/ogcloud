import {
  moderationSettingUpdateBodySettingsReportReasonsItemMax as LONGEST,
  moderationSettingUpdateBodySettingsReportReasonsMax as MOST,
} from "@ogcloud/api-client/zod";
import type { TFunction } from "i18next";
import { useTranslation } from "react-i18next";
import { ListField } from "./list-field.tsx";

/** One a line; the same one twice counts once, as players would read it twice. */
const reasonsIn = (text: string): string[] => {
  const reasons = new Map<string, string>();
  for (const line of text.split("\n")) {
    const reason = line.trim().replaceAll(/\s+/g, " ");
    const key = reason.toLowerCase();
    if (reason !== "" && !reasons.has(key)) reasons.set(key, reason);
  }
  return [...reasons.values()];
};

const LEGACY_CODE = "§";

/** Why the API would refuse these reasons. */
export function reasonsProblem(
  reasons: readonly string[],
  t: TFunction<"web">,
): string | undefined {
  if (reasons.some((reason) => reason.includes(LEGACY_CODE)))
    return t("moderation.reports.code");
  const long = reasons.find((reason) => reason.length > LONGEST);
  if (long !== undefined)
    return t("moderation.reports.long", {
      reason: `${long.slice(0, 20)}…`,
      limit: LONGEST,
    });
  return reasons.length > MOST
    ? t("moderation.reports.many", { limit: MOST })
    : undefined;
}

/** What players can report each other for, one a line in the order they read them (D-0363). */
export function ReasonsField() {
  const { t } = useTranslation("web");
  return (
    <ListField
      label={t("moderation.reports.reasons")}
      hint={t("moderation.reports.reasonsHint")}
      read={reasonsIn}
      write={(reasons) => reasons.join("\n")}
    />
  );
}

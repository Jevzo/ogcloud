import {
  moderationSettingUpdateBodySettingsReportReasonsItemMax as LONGEST,
  moderationSettingUpdateBodySettingsReportReasonsMax as MOST,
} from "@ogcloud/api-client/zod";
import type { TFunction } from "i18next";
import { useTranslation } from "react-i18next";
import { ListField, linesIn, listProblem } from "../../entry-list.tsx";

const LEGACY_CODE = "§";

/** Why the API would refuse these reasons. */
export function reasonsProblem(
  reasons: readonly string[],
  t: TFunction<"web">,
): string | undefined {
  return reasons.some((reason) => reason.includes(LEGACY_CODE))
    ? t("moderation.reports.code")
    : listProblem(reasons, { longest: LONGEST, most: MOST }, t);
}

/** What players can report each other for, in the order they read them (D-0363). */
export function ReasonsField() {
  const { t } = useTranslation("web");
  return (
    <ListField
      ordered
      label={t("moderation.reports.reason")}
      hint={t("moderation.reports.reasonsHint")}
      none={t("moderation.reports.none")}
      read={linesIn}
    />
  );
}

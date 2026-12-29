import type { CaseView } from "@ogcloud/api-client";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { DetailRow } from "../../details.tsx";
import { useModeratorName } from "../moderation/punishment-look.tsx";

/** When a case was opened, who has it or closed it, and since when. */
export function CaseFacts({ view }: { view: CaseView }) {
  const { t } = useTranslation("web");
  const moderatorName = useModeratorName();
  const { openedAt, holder, takenAt, closedAt, closedBy } = view;
  return (
    <>
      <DetailRow label={t("cases.columns.opened")}>
        <Ago at={openedAt} className="" />
      </DetailRow>
      {closedBy != null ? (
        <>
          <DetailRow label={t("cases.facts.closedBy")}>
            {moderatorName(closedBy)}
          </DetailRow>
          <DetailRow label={t("cases.facts.closed")}>
            <Ago at={closedAt} className="" />
          </DetailRow>
        </>
      ) : holder != null ? (
        <>
          <DetailRow label={t("cases.columns.moderator")}>
            {moderatorName(holder)}
          </DetailRow>
          <DetailRow label={t("cases.facts.taken")}>
            <Ago at={takenAt} className="" />
          </DetailRow>
        </>
      ) : null}
    </>
  );
}

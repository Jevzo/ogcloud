import type { CaseView } from "@ogcloud/api-client";
import { useCaseList } from "@ogcloud/api-client/react";
import { Link } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { loadFailure } from "../../errors.ts";
import { ALL_LINK, EventItem, EventsCard } from "../../event-item.tsx";
import { MENTION_LINK } from "../../links.tsx";
import { useCan } from "../../permissions.ts";
import { useModeratorName } from "../moderation/punishment-look.tsx";
import { caseLook, caseName, standingOf } from "./case-look.tsx";

const SHOWN = 6;

/** What a player was reported for, the newest first; each leads to its case. */
export function PlayerCases({
  uuid,
  name,
  enabled,
}: {
  uuid: string;
  name: string;
  enabled: boolean;
}) {
  const { t } = useTranslation("web");
  const canRead = useCan("moderation:read");
  const moderatorName = useModeratorName();
  const cases = useCaseList(
    { playerUuid: uuid, limit: SHOWN },
    { query: { enabled: enabled && canRead } },
  );
  if (!canRead) return null;
  const detailOf = (view: CaseView) => {
    const moderator = view.closedBy ?? view.holder;
    return t(`cases.history.${standingOf(view)}`, {
      name: moderator == null ? "" : moderatorName(moderator),
    });
  };
  return (
    <EventsCard
      title={t("nav.cases")}
      empty={t("cases.never")}
      all={
        cases.data?.data.nextCursor == null ? null : (
          <Link to="/cases" search={{ view: "all", name }} className={ALL_LINK}>
            {t("cases.all")}
          </Link>
        )
      }
      loading={cases.isPending}
      failure={loadFailure(cases, t)}
    >
      {(cases.data?.data.items ?? []).map((view) => (
        <EventItem
          key={view.id}
          {...caseLook(view)}
          title={
            <Link
              to="/cases/$caseId"
              params={{ caseId: view.id }}
              className={MENTION_LINK}
            >{`${caseName(view)} ${view.reasons.join(", ")}`}</Link>
          }
          detail={detailOf(view)}
          at={view.openedAt}
        />
      ))}
    </EventsCard>
  );
}

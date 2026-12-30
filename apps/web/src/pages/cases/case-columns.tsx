import type { CaseView } from "@ogcloud/api-client";
import { columnsFor } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { agoColumn } from "../../columns.tsx";
import { Unknown } from "../../details.tsx";
import { PlayerLink, RECORD_LINK } from "../../links.tsx";
import { useModeratorName } from "../moderation/punishment-look.tsx";
import { CaseBadge, caseName } from "./case-look.tsx";

const columns = columnsFor<CaseView>();

/** The list of cases: which, about whom, what for, how it stands and who has it. */
export function useCaseColumns() {
  const { t } = useTranslation("web");
  const moderatorName = useModeratorName();
  return useMemo(
    () =>
      columns.columns([
        columns.accessor("number", {
          header: () => t("cases.columns.case"),
          cell: ({ row: { original } }) => (
            <Link
              to="/cases/$caseId"
              params={{ caseId: original.id }}
              className={RECORD_LINK}
            >
              {caseName(original)}
            </Link>
          ),
        }),
        columns.accessor("playerName", {
          header: () => t("cases.columns.player"),
          cell: ({ row: { original } }) => (
            <PlayerLink uuid={original.playerUuid}>
              {original.playerName}
            </PlayerLink>
          ),
        }),
        columns.accessor((row) => row.reasons.join(", "), {
          id: "reasons",
          header: () => t("cases.columns.reasons"),
          meta: { text: "rest" },
        }),
        columns.accessor("reports", {
          header: () => t("cases.columns.reports"),
          meta: { numeric: true },
        }),
        columns.accessor("state", {
          header: () => t("cases.columns.state"),
          cell: ({ row: { original } }) => <CaseBadge view={original} />,
        }),
        columns.accessor(
          ({ holder, closedBy }) => {
            const moderator = closedBy ?? holder;
            return moderator == null ? <Unknown /> : moderatorName(moderator);
          },
          {
            id: "moderator",
            header: () => t("cases.columns.moderator"),
            cell: (cell) => (
              <span className="text-text-2">{cell.getValue()}</span>
            ),
          },
        ),
        agoColumn(
          columns,
          "openedAt",
          t("cases.columns.opened"),
          (row) => row.openedAt,
        ),
      ]),
    [t, moderatorName],
  );
}

import type { CaseListParams } from "@ogcloud/api-client";
import {
  getCaseListQueryKey,
  useCaseListHook,
} from "@ogcloud/api-client/react";
import { FilterBar, PageHeader, Segmented } from "@ogcloud/ui";
import { Flag } from "lucide-react";
import { useTranslation } from "react-i18next";
import { DetailRow } from "../../details.tsx";
import { useListFilters } from "../../list-filters.ts";
import { ListPage } from "../../list-page.tsx";
import { usePaged } from "../../paged.ts";
import { placeholderCase } from "../../placeholders.ts";
import { RecordList } from "../../record-list.tsx";
import { PlayerSearch } from "../players/player-search.tsx";
import { useCaseActions } from "./case-actions.tsx";
import { useCaseColumns } from "./case-columns.tsx";
import { CaseFacts } from "./case-facts.tsx";
import { CaseBadge, caseName } from "./case-look.tsx";

/** What each view of the list asks the API for. */
const VIEWS = {
  current: { state: ["OPEN", "TAKEN"] },
  mine: { state: ["TAKEN"], mine: true },
  closed: { state: ["CLOSED"] },
  all: {},
} satisfies Record<string, CaseListParams>;
type View = keyof typeof VIEWS;
const VIEW_NAMES = Object.keys(VIEWS) as View[];

export const CASE_FILTERS = {
  rest: { view: "current" as View, name: "" },
  takes: { view: (value: string) => Object.hasOwn(VIEWS, value) },
};

/** What players reported each other for, and who looks into it, the newest first (D-0363). */
export function CasesPage() {
  const { t } = useTranslation("web");
  const { filters, settled, active, set, clear } = useListFilters(CASE_FILTERS);
  const fetchCases = useCaseListHook();
  const actions = useCaseActions();

  const { view = CASE_FILTERS.rest.view, name } = settled;
  const params: CaseListParams = {
    ...VIEWS[view],
    ...(name === undefined ? {} : { name }),
  };
  const cases = usePaged(getCaseListQueryKey(params), (page) =>
    fetchCases({ ...params, ...page }),
  );

  const columns = useCaseColumns();

  return (
    <ListPage>
      <PageHeader title={t("nav.cases")} />
      <FilterBar onClear={active ? clear : undefined}>
        <Segmented
          label={t("cases.columns.state")}
          options={VIEW_NAMES.map((value) => ({
            value,
            label: t(`cases.views.${value}`),
          }))}
          value={filters.view}
          onValueChange={(next) => set("view", next)}
        />
        <PlayerSearch
          value={filters.name}
          onChange={(next) => set("name", next)}
        />
      </FilterBar>
      <RecordList
        label={t("nav.cases")}
        list={cases}
        columns={columns}
        getRowId={({ id }) => id}
        placeholder={placeholderCase}
        empty={{
          icon: Flag,
          title: t("cases.empty"),
          description: t("cases.emptyDescription"),
          narrowed: active
            ? {
                title: t("cases.noMatch"),
                description: t("cases.noMatchDescription"),
                clear,
              }
            : undefined,
        }}
        page={({ id }) => ({ to: "/cases/$caseId", params: { caseId: id } })}
        actions={(view) => {
          const take = actions.take(view);
          return [take === undefined ? [] : [take], ...actions.others(view)];
        }}
        drawer={(view) => ({
          title: caseName(view),
          badges: <CaseBadge view={view} />,
          facts: (
            <>
              <DetailRow label={t("cases.columns.player")}>
                {view.playerName}
              </DetailRow>
              <DetailRow label={t("cases.columns.reasons")}>
                {view.reasons.join(", ")}
              </DetailRow>
              <DetailRow label={t("cases.columns.reports")}>
                {view.reports}
              </DetailRow>
              <CaseFacts view={view} />
            </>
          ),
        })}
      />
      {actions.dialogs}
    </ListPage>
  );
}

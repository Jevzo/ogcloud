import type { CaseListParams, CaseView } from "@ogcloud/api-client";
import {
  getCaseListQueryKey,
  useCaseListHook,
} from "@ogcloud/api-client/react";
import {
  DataTable,
  EmptyState,
  FilterBar,
  PageHeader,
  type RowActions,
  Segmented,
} from "@ogcloud/ui";
import { useNavigate } from "@tanstack/react-router";
import { ArrowUpRight, Flag } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { loadFailure } from "../../errors.ts";
import { useListFilters } from "../../list-filters.ts";
import { ListCard, ListPage } from "../../list-page.tsx";
import { usePaged } from "../../paged.ts";
import { placeholderCase } from "../../placeholders.ts";
import { PlayerSearch } from "../players/player-search.tsx";
import { useCaseActions } from "./case-actions.tsx";
import { useCaseColumns } from "./case-columns.tsx";
import { CaseDrawer } from "./case-drawer.tsx";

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
  const navigate = useNavigate();
  const { filters, settled, active, set, clear } = useListFilters(CASE_FILTERS);
  const fetchCases = useCaseListHook();
  const actions = useCaseActions();
  const [opened, setOpened] = useState<string | null>(null);

  const { view = CASE_FILTERS.rest.view, name } = settled;
  const params: CaseListParams = {
    ...VIEWS[view],
    ...(name === undefined ? {} : { name }),
  };
  const cases = usePaged(getCaseListQueryKey(params), (page) =>
    fetchCases({ ...params, ...page }),
  );

  const columns = useCaseColumns();
  const open = ({ id }: CaseView) =>
    void navigate({ to: "/cases/$caseId", params: { caseId: id } });
  const actionsFor = (row: CaseView): RowActions => {
    const take = actions.take(row);
    return {
      ...(take === undefined
        ? {}
        : {
            inline: [
              { label: take.label, icon: take.icon, onPress: take.onSelect },
            ],
          }),
      menu: [
        [
          {
            label: t("actions.openPage"),
            icon: ArrowUpRight,
            onSelect: () => open(row),
          },
          ...(take === undefined ? [] : [take]),
        ],
        ...actions.others(row),
      ],
    };
  };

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
      <ListCard paged={cases}>
        <DataTable
          label={t("nav.cases")}
          data={cases.items}
          failure={loadFailure(cases, t)}
          columns={columns}
          getRowId={({ id }) => id}
          placeholder={placeholderCase}
          actions={actionsFor}
          onRowOpen={({ id }) => setOpened(id)}
          loading={cases.pending}
          partial={cases.hasMore}
          fills
          empty={
            <EmptyState
              icon={Flag}
              title={t(active ? "cases.noMatch" : "cases.empty")}
              description={t(
                active ? "cases.noMatchDescription" : "cases.emptyDescription",
              )}
            />
          }
        />
      </ListCard>
      <CaseDrawer
        view={cases.items.find(({ id }) => id === opened) ?? null}
        onClose={() => setOpened(null)}
        onOpenPage={open}
        actions={actions}
      />
      {actions.dialogs}
    </ListPage>
  );
}

import type { PunishmentListParams, PunishmentView } from "@ogcloud/api-client";
import {
  getPunishmentListQueryKey,
  usePunishmentListHook,
} from "@ogcloud/api-client/react";
import {
  columnsFor,
  DataTable,
  EmptyState,
  FilterBar,
  Input,
  PageHeader,
  type RowActions,
  Segmented,
  Select,
} from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { Gavel } from "lucide-react";
import { useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { agoColumn, RECORD_LINK } from "../../columns.tsx";
import { loadFailure } from "../../errors.ts";
import { useListFilters } from "../../list-filters.ts";
import { ListCard, ListPage } from "../../list-page.tsx";
import { LoadMore } from "../../load-more.tsx";
import { usePaged } from "../../paged.ts";
import { useCanOpen } from "../../permissions.ts";
import { placeholderPunishment } from "../../placeholders.ts";
import { LIVE_REFRESH_MS } from "../../timing.ts";
import { usePunishmentActions } from "./punishment-actions.tsx";
import { PunishmentDrawer } from "./punishment-drawer.tsx";
import {
  EndCell,
  lengthOf,
  PUNISHMENT_KINDS,
  type PunishmentKind,
  PunishmentKindBadge,
  PunishmentStateBadge,
  useLengthText,
  useModeratorName,
} from "./punishment-look.tsx";

const ANY = "all";
const STATES = [ANY, "running", "over"] as const;
type State = (typeof STATES)[number];

const isKind = (value: string): value is PunishmentKind =>
  PUNISHMENT_KINDS.some((kind) => kind === value);

export const PUNISHMENT_FILTERS = {
  rest: {
    state: ANY as State,
    kind: ANY as PunishmentKind | typeof ANY,
    name: "",
  },
  takes: {
    state: (value: string) => STATES.some((state) => state === value),
    kind: isKind,
  },
};

const columns = columnsFor<PunishmentView>();

/** Kicks have no length and sort before every mute and ban, those that never end after them. */
const sortedLength = (row: PunishmentView) =>
  row.kind === "KICK" ? 0 : (lengthOf(row) ?? Number.POSITIVE_INFINITY);

/** What never ends comes after every date, and a kick, which has no end, before. */
const sortedEnd = ({ kind, liftedAt, endsAt }: PunishmentView) =>
  kind === "KICK" ? "" : (liftedAt ?? endsAt ?? "never");

/** Every mute, kick and ban of the network, the newest first (D-0364). */
export function PunishmentsPage() {
  const { t } = useTranslation("web");
  const { filters, settled, active, set, clear } =
    useListFilters(PUNISHMENT_FILTERS);
  const fetchPunishments = usePunishmentListHook();
  const lengthText = useLengthText();
  const moderatorName = useModeratorName();
  const canOpenPlayers = useCanOpen("/players");
  const actions = usePunishmentActions();
  const [opened, setOpened] = useState<string | null>(null);

  const { state, kind, name } = settled;
  const params: PunishmentListParams = {
    ...(state === undefined || state === ANY
      ? {}
      : { running: state === "running" }),
    ...(kind === undefined || kind === ANY ? {} : { kind }),
    ...(name === undefined ? {} : { name }),
  };
  const punishments = usePaged(
    getPunishmentListQueryKey(params),
    (page) => fetchPunishments({ ...params, ...page }),
    { refetchInterval: LIVE_REFRESH_MS },
  );

  const punishmentColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor((row) => row.playerName ?? "", {
          id: "player",
          header: () => t("punishments.columns.player"),
          cell: ({ row: { original } }) =>
            original.playerName == null ? (
              <span className="text-text-3">{t("punishments.erased")}</span>
            ) : canOpenPlayers ? (
              <Link
                to="/players/$playerId"
                params={{ playerId: original.playerUuid }}
                className={RECORD_LINK}
              >
                {original.playerName}
              </Link>
            ) : (
              <span className="font-label">{original.playerName}</span>
            ),
        }),
        columns.accessor("kind", {
          header: () => t("punishments.columns.kind"),
          cell: (cell) => <PunishmentKindBadge kind={cell.getValue()} />,
        }),
        columns.accessor("reason", {
          header: () => t("punishments.columns.reason"),
          meta: { text: "rest" },
        }),
        columns.accessor(sortedLength, {
          id: "length",
          header: () => t("punishments.columns.length"),
          cell: ({ row: { original } }) =>
            original.kind === "KICK" ? (
              <span className="text-text-2">—</span>
            ) : (
              lengthText(lengthOf(original))
            ),
        }),
        columns.accessor((row) => moderatorName(row.issuedBy), {
          id: "by",
          header: () => t("punishments.columns.by"),
          cell: (cell) => (
            <span className="text-text-2">{cell.getValue()}</span>
          ),
        }),
        agoColumn(
          columns,
          "issuedAt",
          t("punishments.columns.at"),
          (row) => row.issuedAt,
        ),
        columns.display({
          id: "state",
          header: () => t("punishments.columns.state"),
          cell: ({ row: { original } }) => (
            <PunishmentStateBadge punishment={original} />
          ),
        }),
        columns.accessor(sortedEnd, {
          id: "end",
          header: () => t("punishments.columns.end"),
          cell: ({ row: { original } }) => <EndCell punishment={original} />,
        }),
      ]),
    [t, lengthText, moderatorName, canOpenPlayers],
  );
  const actionsFor = (row: PunishmentView): RowActions => {
    const items = actions.itemsFor(row);
    return {
      ...(items.length === 0
        ? {}
        : {
            inline: items.map(({ label, icon, onSelect }) => ({
              label,
              icon,
              onPress: onSelect,
            })),
          }),
      menu: items.length === 0 ? [] : [items],
    };
  };

  return (
    <ListPage>
      <PageHeader title={t("nav.punishments")} />
      <FilterBar onClear={active ? clear : undefined}>
        <Segmented
          label={t("punishments.columns.state")}
          options={STATES.map((value) => ({
            value,
            label: t(`punishments.filters.states.${value}`),
          }))}
          value={filters.state}
          onValueChange={(next) => set("state", next)}
        />
        <Select
          className="w-40"
          aria-label={t("punishments.columns.kind")}
          options={[
            { value: ANY, label: t("punishments.filters.allKinds") },
            ...PUNISHMENT_KINDS.map((value) => ({
              value,
              label: t(`punishments.kind.${value}`),
            })),
          ]}
          value={filters.kind}
          onValueChange={(next) => set("kind", next)}
        />
        <Input
          className="w-64"
          type="search"
          aria-label={t("players.search")}
          placeholder={t("players.search")}
          value={filters.name}
          onChange={(event) => set("name", event.target.value)}
        />
      </FilterBar>
      <ListCard>
        <DataTable
          label={t("nav.punishments")}
          data={punishments.items}
          failure={loadFailure(punishments, t)}
          columns={punishmentColumns}
          getRowId={({ id }) => id}
          placeholder={placeholderPunishment}
          actions={actionsFor}
          onRowOpen={({ id }) => setOpened(id)}
          loading={punishments.pending}
          partial={punishments.hasMore}
          fills
          empty={
            <EmptyState
              icon={Gavel}
              title={t(active ? "punishments.noMatch" : "punishments.empty")}
              description={t(
                active
                  ? "punishments.noMatchDescription"
                  : "punishments.emptyDescription",
              )}
            />
          }
        />
        <LoadMore paged={punishments} />
      </ListCard>
      <PunishmentDrawer
        punishment={punishments.items.find(({ id }) => id === opened) ?? null}
        onClose={() => setOpened(null)}
        actions={actions}
      />
      {actions.dialogs}
    </ListPage>
  );
}

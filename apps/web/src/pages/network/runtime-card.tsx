import type { RuntimeProfileView } from "@ogcloud/api-client";
import {
  useGroupList,
  useRuntimeList,
  useRuntimeRollout,
  useServerList,
} from "@ogcloud/api-client/react";
import { Card, columnsFor, DataTable, EmptyState } from "@ogcloud/ui";
import { Package, RefreshCw } from "lucide-react";
import { Fragment, useMemo } from "react";
import { useTranslation } from "react-i18next";
import { agoColumn } from "../../columns.tsx";
import { loadFailure } from "../../errors.ts";
import { useStartJob } from "../../jobs.tsx";
import { GroupLink } from "../../links.tsx";
import { usePendingAction } from "../../pending-action.ts";
import { useCan } from "../../permissions.ts";
import { placeholderGroup, placeholderRuntime } from "../../placeholders.ts";
import { RollDialog } from "../../roll-dialog.tsx";

const columns = columnsFor<RuntimeProfileView>();

// Stands in for the groups until they are read, so that their column is there from the start.
const WAITING_GROUPS = [placeholderGroup];

/** Which groups run on a runtime, `undefined` for a role that may not see groups, and whether they are still read. */
function useGroupsOn(): {
  groupsOn: ((profileId: string) => string[]) | undefined;
  waiting: boolean;
} {
  const canRead = useCan("groups:read");
  const list = useGroupList({ query: { enabled: canRead } });
  const waiting = canRead && list.isPending;
  const groups = waiting ? WAITING_GROUPS : list.data?.data;
  const groupsOn = useMemo(
    () =>
      groups === undefined
        ? undefined
        : (profileId: string) =>
            groups
              .filter(({ settings }) => settings.profileId === profileId)
              .map(({ id }) => id),
    [groups],
  );
  return { groupsOn, waiting };
}

/** The runtimes groups can run and who does; a rollout replaces a runtime's servers with ones on its newest files. */
export function RuntimeCard({ anchor }: { anchor: string }) {
  const { t } = useTranslation("web");
  const canWrite = useCan("network:write");
  const { groupsOn, waiting } = useGroupsOn();
  const runtime = useRuntimeList();
  const rollout = useRuntimeRollout();
  const pending = usePendingAction<"rollout", RuntimeProfileView>();
  const name = pending.target?.name ?? "";
  const send = useStartJob(
    rollout.mutateAsync,
    () => t("network.runtime.started", { name }),
    () => name,
  );

  const profileColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("name", {
          header: () => t("fields.runtime"),
          cell: (cell) => <span className="font-label">{cell.getValue()}</span>,
        }),
        columns.accessor("javaVersion", {
          header: () => t("network.runtime.java"),
          meta: { numeric: true },
        }),
        ...(groupsOn === undefined
          ? []
          : [
              columns.accessor(({ id }) => groupsOn(id).join(", "), {
                id: "groups",
                header: () => t("network.runtime.usedBy"),
                meta: { text: "rest" },
                cell: (cell) => {
                  const ids = groupsOn(cell.row.original.id);
                  return ids.length === 0 ? (
                    <span className="text-text-3">
                      {t("network.runtime.unused")}
                    </span>
                  ) : (
                    ids.map((id, index) => (
                      <Fragment key={id}>
                        {index === 0 ? null : ", "}
                        <GroupLink id={id} />
                      </Fragment>
                    ))
                  );
                },
              }),
            ]),
        agoColumn(columns, "stored", t("network.runtime.stored"), (profile) =>
          profile.artifacts
            .map((artifact) => artifact.storedAt)
            .sort()
            .at(-1),
        ),
      ]),
    [t, groupsOn],
  );

  return (
    <Card id={anchor} flush title={t("network.runtime.title")}>
      <p className="mb-2 px-4 text-small text-text-3">
        {t("network.runtime.description")}
      </p>
      <DataTable
        label={t("network.runtime.title")}
        data={runtime.data?.data ?? []}
        failure={loadFailure(runtime, t)}
        columns={profileColumns}
        getRowId={(profile) => profile.id}
        placeholder={placeholderRuntime}
        actions={
          canWrite
            ? (profile) =>
                // Without a group on it there is nothing to replace.
                groupsOn?.(profile.id).length === 0
                  ? []
                  : [
                      [
                        {
                          label: t("network.runtime.rollout"),
                          icon: RefreshCw,
                          inline: true,
                          onSelect: () => pending.open("rollout", profile),
                        },
                      ],
                    ]
            : undefined
        }
        loading={runtime.isPending || waiting}
        empty={
          <EmptyState
            icon={Package}
            title={t("network.runtime.empty")}
            description={t("network.runtime.emptyDescription")}
          />
        }
      />
      {pending.target === undefined ? null : (
        <RollDialog
          open={pending.isOpen("rollout")}
          onOpenChange={pending.onOpenChange}
          title={t("network.runtime.confirmTitle", { name })}
          description={
            <Replaced
              profile={pending.target}
              groupIds={groupsOn?.(pending.target.id)}
            />
          }
          confirmLabel={t("network.runtime.rollout")}
          onConfirm={(batchSize) =>
            send({ profileId: pending.target?.id ?? "", data: { batchSize } })
          }
        />
      )}
    </Card>
  );
}

/** What a rollout replaces, as far as the role may know: how many servers, and of which groups. */
function Replaced({
  profile,
  groupIds,
}: {
  profile: RuntimeProfileView;
  groupIds: string[] | undefined;
}) {
  const { t, i18n } = useTranslation("web");
  const servers = useServerList(undefined, {
    query: { enabled: useCan("servers:read") },
  }).data?.data;
  const count = servers?.filter(
    ({ profileId }) => profileId === profile.id,
  ).length;
  const list = new Intl.ListFormat(i18n.language, { type: "conjunction" });
  return (
    <>
      {groupIds === undefined
        ? t("network.runtime.replaced", { name: profile.name })
        : !count
          ? t("network.runtime.replacedOf", { groups: list.format(groupIds) })
          : t("network.runtime.replacedCount", {
              count,
              groups: list.format(groupIds),
            })}{" "}
      {t("network.runtime.replacedHow")}
    </>
  );
}

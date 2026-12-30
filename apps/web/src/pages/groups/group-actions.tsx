import type { GroupOverview } from "@ogcloud/api-client";
import {
  getGroupDeletedQueryKey,
  getGroupListQueryKey,
  getJobListQueryKey,
  getOverviewGetQueryKey,
  useCrashLoopResumeHook,
  useGroupDeleteHook,
  useGroupRestartHook,
  useGroupRestoreHook,
  useGroupSetMaintenanceHook,
} from "@ogcloud/api-client/react";
import {
  ConfirmDialog,
  type MenuGroup,
  type MenuItem,
  type Press,
  useToast,
} from "@ogcloud/ui";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import {
  CirclePlay,
  Construction,
  type LucideIcon,
  Play,
  Plus,
  RotateCw,
  Trash2,
} from "lucide-react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { useStartJob } from "../../jobs.tsx";
import { usePendingAction } from "../../pending-action.ts";
import { useCan, useCanOpen } from "../../permissions.ts";
import { invalidatePaths } from "../../queries.ts";
import type { RecordPage } from "../../record-drawer.tsx";
import { restartInMaintenance } from "../../restart.ts";
import { RollDialog } from "../../roll-dialog.tsx";
import { RequestServerDialog } from "../servers/request-server-dialog.tsx";
import { useMaintenanceEffect } from "./maintenance-effect.ts";

/** What the actions need to know about a group. */
export type GroupState = Pick<
  GroupOverview,
  "id" | "type" | "maintenance" | "crashLoopPaused"
>;

// A group's id is its name.
const byId = (id: string) => id;

type GroupAction =
  | "startMaintenance"
  | "endMaintenance"
  | "requestServer"
  | "restart"
  | "resume"
  | "delete";

function useGroupMutations() {
  const setMaintenance = useGroupSetMaintenanceHook();
  const restart = useGroupRestartHook();
  const resume = useCrashLoopResumeHook();
  const remove = useGroupDeleteHook();
  const restore = useGroupRestoreHook();
  const client = useQueryClient();
  const refresh = (...more: string[]) =>
    invalidatePaths(client, [
      getGroupListQueryKey()[0],
      getGroupDeletedQueryKey()[0],
      getOverviewGetQueryKey()[0],
      ...more,
    ]);
  const settle = { onSettled: () => refresh() };
  return {
    maintenance: useMutation({
      mutationFn: (change: { id: string; on: boolean }) =>
        setMaintenance(change.id, { enabled: change.on }),
      ...settle,
    }),
    restart: useMutation({
      mutationFn: (roll: { id: string; batchSize: number }) =>
        restart(roll.id, { batchSize: roll.batchSize }),
      ...settle,
    }),
    resume: useMutation({ mutationFn: (id: string) => resume(id), ...settle }),
    remove: useMutation({
      mutationFn: (id: string) => remove(id),
      // Not waited for, so a group's page is left before a read says that it is gone. Deleting is a job, too.
      onSettled: () => void refresh(getJobListQueryKey()[0]),
    }),
    restore: useMutation({
      mutationFn: (id: string) => restore(id),
      ...settle,
    }),
  };
}

/**
 * A group's actions with the confirmations they need (D-0210): maintenance asks first, a restart starts it where it is
 * off, since the API restarts only a group in maintenance, and a delete can be undone, since deleted groups stay
 * restorable for a while (D-0043). The overview, the groups list and a group's page share them.
 */
export function useGroupActions(options: { onDeleted?: () => void } = {}): {
  /** Its page, for those who may open it. */
  pageOf: (group: Pick<GroupState, "id">) => RecordPage | undefined;
  actionsFor: (group: GroupState) => MenuGroup[];
  request: (action: GroupAction, group: GroupState) => ReturnType<Press>;
  /** Brings a deleted group back. */
  restore: (id: string) => Promise<boolean>;
  canWrite: boolean;
  dialogs: ReactNode;
} {
  const { t } = useTranslation("web");
  const canWrite = useCan("groups:write");
  const canRequest = useCan("servers:command");
  const canOpen = useCanOpen("/groups");
  const mutations = useGroupMutations();
  const toast = useToast();
  const effectOf = useMaintenanceEffect();
  const endMaintenance = useSend(
    (id: string) => mutations.maintenance.mutateAsync({ id, on: false }),
    {
      record: byId,
      done: (_, id) => t("groups.actions.maintenanceEnded", { id }),
    },
  );
  const startMaintenance = useSend(
    (id: string) => mutations.maintenance.mutateAsync({ id, on: true }),
    {
      record: byId,
      done: (_, id) => t("groups.actions.maintenanceStarted", { id }),
    },
  );
  const resume = useSend(mutations.resume.mutateAsync, {
    record: byId,
    done: (_, id) => t("groups.actions.resumed", { id }),
  });
  const restore = useSend(mutations.restore.mutateAsync, {
    record: byId,
    done: (_, id) => t("groups.actions.restored", { id }),
  });
  const pending = usePendingAction<
    Exclude<GroupAction, "endMaintenance" | "resume">,
    GroupState
  >();
  const restart = useStartJob(
    ({ group, batchSize }: { group: GroupState; batchSize: number }) => {
      const { id, maintenance } = group;
      return restartInMaintenance({
        maintenance,
        startMaintenance: () =>
          mutations.maintenance.mutateAsync({ id, on: true }),
        restart: () => mutations.restart.mutateAsync({ id, batchSize }),
        onKept: () => {
          toast({ message: t("groups.actions.maintenanceStarted", { id }) });
          // The dialog stays open for another try, before which nothing has to start any more.
          pending.open("restart", { ...group, maintenance: true });
        },
      });
    },
    ({ group: { id } }) => t("groups.actions.restarting", { id }),
    ({ group: { id } }) => id,
  );
  const remove = useSend(mutations.remove.mutateAsync, {
    record: byId,
    done: (_, id) => ({
      message: t("groups.actions.deleted", { id }),
      action: {
        label: t("groups.actions.undo"),
        onPress: () => void restore(id),
      },
    }),
    onDone: () => options.onDeleted?.(),
  });

  const request = (
    action: GroupAction,
    group: GroupState,
  ): ReturnType<Press> => {
    switch (action) {
      case "endMaintenance":
        return endMaintenance(group.id);
      case "resume":
        return resume(group.id);
      default:
        pending.open(action, group);
    }
  };
  const item = (
    action: GroupAction,
    group: GroupState,
    icon: LucideIcon,
    look: { danger?: boolean; inline?: boolean } = {},
  ): MenuItem => ({
    label: t(`groups.actions.${action}`),
    icon,
    ...look,
    onSelect: () => request(action, group),
  });
  // Their players have nowhere else to go, so starting maintenance throws them off the network.
  const disconnects = (group: GroupState) =>
    !group.maintenance && ["proxy", "default"].includes(effectOf(group));

  const pageOf = ({ id }: Pick<GroupState, "id">): RecordPage | undefined =>
    canOpen ? { to: "/groups/$groupId", params: { groupId: id } } : undefined;
  const actionsFor = (group: GroupState): MenuGroup[] => {
    const danger = disconnects(group);
    const items = [
      ...(canWrite && group.crashLoopPaused
        ? [item("resume", group, CirclePlay, { inline: true })]
        : []),
      ...(canRequest
        ? [item("requestServer", group, Plus, { inline: true })]
        : []),
      ...(canWrite
        ? [
            group.maintenance
              ? item("endMaintenance", group, Play, { inline: true })
              : item("startMaintenance", group, Construction, {
                  inline: true,
                  danger,
                }),
            item("restart", group, RotateCw, { danger }),
            // The API keeps the group where players land.
            ...(effectOf(group) === "default"
              ? []
              : [item("delete", group, Trash2, { danger: true })]),
          ]
        : []),
    ];
    return [
      items.filter((entry) => entry.danger !== true),
      items.filter((entry) => entry.danger === true),
    ];
  };

  const target = pending.target;
  const id = target?.id ?? "";
  const consequences = t(
    `groups.confirm.maintenanceDescription.${effectOf(target)}`,
    { id },
  );
  const dialogs =
    target === undefined ? null : (
      <>
        <ConfirmDialog
          open={pending.isOpen("startMaintenance")}
          onOpenChange={pending.onOpenChange}
          title={t("groups.confirm.maintenanceTitle", { id })}
          description={consequences}
          confirmLabel={t("groups.actions.startMaintenance")}
          danger={disconnects(target)}
          onConfirm={() => startMaintenance(id)}
        />
        <RollDialog
          open={pending.isOpen("restart")}
          onOpenChange={pending.onOpenChange}
          title={t("groups.confirm.restartTitle", { id })}
          description={t(
            target.type === "STATIC"
              ? "groups.confirm.restartStatic"
              : "groups.confirm.restartDescription",
            { id },
          )}
          single={target.type === "STATIC"}
          maintenance={target.maintenance ? undefined : consequences}
          confirmLabel={t("groups.actions.restart")}
          danger={disconnects(target)}
          onConfirm={(batchSize) => restart({ group: target, batchSize })}
        />
        <RequestServerDialog
          open={pending.isOpen("requestServer")}
          onOpenChange={pending.onOpenChange}
          groupIds={[id]}
        />
        <ConfirmDialog
          open={pending.isOpen("delete")}
          onOpenChange={pending.onOpenChange}
          title={t("groups.confirm.deleteTitle", { id })}
          description={t(
            target.type === "PROXY"
              ? "groups.confirm.deleteDescription.proxy"
              : "groups.confirm.deleteDescription.backend",
          )}
          confirmLabel={t("groups.actions.delete")}
          danger
          onConfirm={() => remove(id)}
        />
      </>
    );
  return { pageOf, actionsFor, request, restore, canWrite, dialogs };
}

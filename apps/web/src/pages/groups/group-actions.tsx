import type { GroupViewType } from "@ogcloud/api-client";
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
} from "@ogcloud/ui";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import {
  Construction,
  type LucideIcon,
  Play,
  RotateCw,
  Trash2,
} from "lucide-react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { useJobStarted } from "../../jobs.tsx";
import { usePendingAction } from "../../pending-action.ts";
import { useCan, useCanOpen } from "../../permissions.ts";
import { invalidatePaths } from "../../queries.ts";
import type { RecordPage } from "../../record-drawer.tsx";
import { RollDialog } from "../../roll-dialog.tsx";
import { useMaintenanceEffect } from "./maintenance-effect.ts";

interface GroupRef {
  id: string;
  type: GroupViewType;
}

/** What the actions need to know about a group, from the overview or the groups list. */
export interface GroupState extends GroupRef {
  maintenance: boolean;
  crashLoopPaused: boolean;
}

export type GroupAction =
  | "startMaintenance"
  | "endMaintenance"
  | "restart"
  | "resume"
  | "delete"
  | "restore";

function useGroupMutations() {
  const setMaintenance = useGroupSetMaintenanceHook();
  const restart = useGroupRestartHook();
  const resume = useCrashLoopResumeHook();
  const remove = useGroupDeleteHook();
  const restore = useGroupRestoreHook();
  const client = useQueryClient();
  const refresh = () =>
    invalidatePaths(client, [
      getGroupListQueryKey()[0],
      getGroupDeletedQueryKey()[0],
      getOverviewGetQueryKey()[0],
      getJobListQueryKey()[0],
    ]);
  const settle = { onSettled: refresh };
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
      // Not waited for, so a group's page is left before a read says that it is gone.
      onSettled: () => void refresh(),
    }),
    restore: useMutation({
      mutationFn: (id: string) => restore(id),
      ...settle,
    }),
  };
}

/**
 * A group's actions with the confirmations they need (D-0210): maintenance asks first, a restart needs maintenance
 * (as the API requires), and a delete can be undone, since deleted groups stay restorable for a while (D-0043). The
 * overview, the groups list and a group's page share them.
 */
export function useGroupActions(options: { onDeleted?: () => void } = {}): {
  /** Its page, for those who may open it. */
  pageOf: (group: GroupRef) => RecordPage | undefined;
  actionsFor: (group: GroupState) => MenuGroup[];
  request: (action: GroupAction, group: GroupRef) => ReturnType<Press>;
  canWrite: boolean;
  dialogs: ReactNode;
} {
  const { t } = useTranslation("web");
  const canWrite = useCan("groups:write");
  const canOpen = useCanOpen("/groups");
  const mutations = useGroupMutations();
  const jobStarted = useJobStarted();
  const endMaintenance = useSend(
    (id: string) => mutations.maintenance.mutateAsync({ id, on: false }),
    { done: (_, id) => t("groups.actions.maintenanceEnded", { id }) },
  );
  const startMaintenance = useSend(
    (id: string) => mutations.maintenance.mutateAsync({ id, on: true }),
    { done: (_, id) => t("groups.actions.maintenanceStarted", { id }) },
  );
  const resume = useSend(mutations.resume.mutateAsync, {
    done: (_, id) => t("groups.actions.resumed", { id }),
  });
  const restore = useSend(mutations.restore.mutateAsync, {
    done: (_, id) => t("groups.actions.restored", { id }),
  });
  const restart = useSend(mutations.restart.mutateAsync, {
    done: (_, { id }) => jobStarted(t("groups.actions.restarting", { id })),
  });
  const remove = useSend(mutations.remove.mutateAsync, {
    done: (_, id) => ({
      message: t("groups.actions.deleted", { id }),
      action: {
        label: t("groups.actions.undo"),
        onPress: () => void restore(id),
      },
    }),
    onDone: () => options.onDeleted?.(),
  });
  const confirming = usePendingAction<
    "startMaintenance" | "restart" | "delete",
    GroupRef
  >();
  const effect = useMaintenanceEffect(
    confirming.isOpen("startMaintenance") ? confirming.target : undefined,
  );

  const request = (action: GroupAction, group: GroupRef): ReturnType<Press> => {
    switch (action) {
      case "endMaintenance":
        return endMaintenance(group.id);
      case "resume":
        return resume(group.id);
      case "restore":
        return restore(group.id);
      default:
        confirming.open(action, group);
    }
  };
  const item = (
    action: GroupAction,
    group: GroupRef,
    icon: LucideIcon,
    look: { danger?: boolean; inline?: boolean } = {},
  ): MenuItem => ({
    label: t(`groups.actions.${action}`),
    icon,
    ...look,
    onSelect: () => request(action, group),
  });

  const pageOf = ({ id }: GroupRef): RecordPage | undefined =>
    canOpen ? { to: "/groups/$groupId", params: { groupId: id } } : undefined;
  const actionsFor = (group: GroupState): MenuGroup[] => [
    ...(canWrite
      ? [
          [
            group.maintenance
              ? item("endMaintenance", group, Play, { inline: true })
              : item("startMaintenance", group, Construction, { inline: true }),
            ...(group.maintenance ? [item("restart", group, RotateCw)] : []),
            ...(group.crashLoopPaused ? [item("resume", group, Play)] : []),
          ],
          [item("delete", group, Trash2, { danger: true })],
        ]
      : []),
  ];

  const id = confirming.target?.id ?? "";
  const dialogs = (
    <>
      <ConfirmDialog
        open={confirming.isOpen("startMaintenance")}
        onOpenChange={confirming.onOpenChange}
        title={t("groups.confirm.maintenanceTitle", { id })}
        description={t(`groups.confirm.maintenanceDescription.${effect}`, {
          id,
        })}
        confirmLabel={t("groups.actions.startMaintenance")}
        onConfirm={() => startMaintenance(id)}
      />
      <RollDialog
        open={confirming.isOpen("restart")}
        onOpenChange={confirming.onOpenChange}
        title={t("groups.confirm.restartTitle", { id })}
        description={t("groups.confirm.restartDescription", { id })}
        confirmLabel={t("groups.actions.restart")}
        onConfirm={(batchSize) => restart({ id, batchSize })}
      />
      <ConfirmDialog
        open={confirming.isOpen("delete")}
        onOpenChange={confirming.onOpenChange}
        title={t("groups.confirm.deleteTitle", { id })}
        description={t("groups.confirm.deleteDescription")}
        confirmLabel={t("groups.actions.delete")}
        danger
        onConfirm={() => remove(id)}
      />
    </>
  );
  return { pageOf, actionsFor, request, canWrite, dialogs };
}

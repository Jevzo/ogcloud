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
  type MenuItem,
  type RowActions,
  useToast,
} from "@ogcloud/ui";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import {
  ArrowUpRight,
  Construction,
  type LucideIcon,
  Play,
  RotateCw,
  Trash2,
} from "lucide-react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useConfirmFailure, useFailureToast } from "../../errors.ts";
import { usePendingAction } from "../../pending-action.ts";
import { useCan, useCanOpen } from "../../permissions.ts";
import { invalidatePaths } from "../../queries.ts";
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

/** How a restore ended; it lives on the mutation, so the undo toast still reports after its page is gone. */
interface RestoreOutcome {
  onSuccess: (answer: unknown, id: string) => void;
  onError: (error: unknown) => void;
}

function useGroupMutations(restoreOutcome: RestoreOutcome) {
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
      ...restoreOutcome,
    }),
  };
}

/**
 * A group's actions with the confirmations they need (D-0210): maintenance asks first, a restart needs maintenance
 * (as the API requires), and a delete can be undone, since deleted groups stay restorable for a while (D-0043). The
 * overview, the groups list and a group's page share them.
 */
export function useGroupActions(options: { onDeleted?: () => void } = {}): {
  actionsFor: (group: GroupState) => RowActions;
  request: (action: GroupAction, group: GroupRef) => void;
  canWrite: boolean;
  dialogs: ReactNode;
} {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  const keepOpen = useConfirmFailure();
  const navigate = useNavigate();
  const canWrite = useCan("groups:write");
  const canOpen = useCanOpen("/groups");
  const mutations = useGroupMutations({
    onSuccess: (_, id) =>
      toast({ message: t("groups.actions.restored", { id }) }),
    onError: failed,
  });
  const confirming = usePendingAction<
    "startMaintenance" | "restart" | "delete",
    GroupRef
  >();
  const effect = useMaintenanceEffect(
    confirming.isOpen("startMaintenance") ? confirming.target : undefined,
  );

  const restore = (id: string) => mutations.restore.mutate(id);
  const request = (action: GroupAction, group: GroupRef) => {
    const { id } = group;
    switch (action) {
      case "endMaintenance":
        mutations.maintenance.mutate(
          { id, on: false },
          {
            onSuccess: () =>
              toast({ message: t("groups.actions.maintenanceEnded", { id }) }),
            onError: failed,
          },
        );
        return;
      case "resume":
        mutations.resume.mutate(id, {
          onSuccess: () =>
            toast({ message: t("groups.actions.resumed", { id }) }),
          onError: failed,
        });
        return;
      case "restore":
        restore(id);
        return;
      default:
        confirming.open(action, group);
    }
  };
  const item = (
    action: GroupAction,
    group: GroupRef,
    icon: LucideIcon,
    danger = false,
  ): MenuItem => ({
    label: t(`groups.actions.${action}`),
    icon,
    danger,
    onSelect: () => request(action, group),
  });

  const actionsFor = (group: GroupState): RowActions => {
    const [toggle, toggleIcon] = group.maintenance
      ? (["endMaintenance", Play] as const)
      : (["startMaintenance", Construction] as const);
    const maintenance = item(toggle, group, toggleIcon);
    return {
      ...(canWrite
        ? {
            inline: [
              {
                label: maintenance.label,
                icon: toggleIcon,
                onPress: maintenance.onSelect,
              },
            ],
          }
        : {}),
      menu: [
        ...(canOpen
          ? [
              [
                {
                  label: t("groups.actions.open"),
                  icon: ArrowUpRight,
                  onSelect: () =>
                    navigate({
                      to: "/groups/$groupId",
                      params: { groupId: group.id },
                    }),
                },
              ],
            ]
          : []),
        ...(canWrite
          ? [
              [
                maintenance,
                ...(group.maintenance
                  ? [item("restart", group, RotateCw)]
                  : []),
                ...(group.crashLoopPaused ? [item("resume", group, Play)] : []),
              ],
              [item("delete", group, Trash2, true)],
            ]
          : []),
      ],
    };
  };

  const id = confirming.target?.id ?? "";
  const done = (message: string) => () => toast({ message });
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
        onConfirm={() =>
          mutations.maintenance
            .mutateAsync({ id, on: true })
            .then(
              done(t("groups.actions.maintenanceStarted", { id })),
              keepOpen,
            )
        }
      />
      <RollDialog
        open={confirming.isOpen("restart")}
        onOpenChange={confirming.onOpenChange}
        title={t("groups.confirm.restartTitle", { id })}
        description={t("groups.confirm.restartDescription", { id })}
        confirmLabel={t("groups.actions.restart")}
        onConfirm={(batchSize) =>
          mutations.restart
            .mutateAsync({ id, batchSize })
            .then(done(t("groups.actions.restarting", { id })), keepOpen)
        }
      />
      <ConfirmDialog
        open={confirming.isOpen("delete")}
        onOpenChange={confirming.onOpenChange}
        title={t("groups.confirm.deleteTitle", { id })}
        description={t("groups.confirm.deleteDescription")}
        confirmLabel={t("groups.actions.delete")}
        danger
        onConfirm={() =>
          mutations.remove.mutateAsync(id).then(() => {
            toast({
              message: t("groups.actions.deleted", { id }),
              action: {
                label: t("groups.actions.undo"),
                onPress: () => restore(id),
              },
            });
            options.onDeleted?.();
          }, keepOpen)
        }
      />
    </>
  );
  return { actionsFor, request, canWrite, dialogs };
}

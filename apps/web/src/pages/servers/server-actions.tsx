import type { ServerViewGroupType, ServerViewState } from "@ogcloud/api-client";
import {
  getOverviewGetQueryKey,
  getServerListQueryKey,
  useServerKill,
  useServerPushTemplate,
  useServerStop,
} from "@ogcloud/api-client/react";
import { ConfirmDialog, type MenuGroup, type MenuItem } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import {
  ArrowRightLeft,
  LogOut,
  type LucideIcon,
  OctagonX,
  Square,
  SquareTerminal,
  Upload,
} from "lucide-react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { usePendingAction } from "../../pending-action.ts";
import { useCan } from "../../permissions.ts";
import { invalidatePaths } from "../../queries.ts";
import { useBackendGroupIds } from "../groups/group-ids.ts";
import { CommandDialog } from "./command-dialog.tsx";
import { KickPlayersDialog } from "./kick-players-dialog.tsx";
import { MovePlayersDialog } from "./move-players-dialog.tsx";

/** What the actions need to know about a server. */
export interface ServerRef {
  id: string;
  displayName: string;
  groupId: string;
  groupType: ServerViewGroupType;
  state: ServerViewState;
}

export type ServerAction =
  "stop" | "kill" | "push" | "move" | "kick" | "command";

export const SERVER_ACTION_ICONS: Record<ServerAction, LucideIcon> = {
  command: SquareTerminal,
  move: ArrowRightLeft,
  push: Upload,
  stop: Square,
  kick: LogOut,
  kill: OctagonX,
};
const DANGEROUS: readonly ServerAction[] = ["kick", "kill"];
/** Those a server's row and drawer show beside the menu. */
const EVERYDAY: readonly ServerAction[] = ["move", "stop"];

// Only these have players, a console and files to push.
const IN_SERVICE: readonly ServerViewState[] = ["RUNNING", "DRAINING"];
const ENDING: readonly ServerViewState[] = ["STOPPING", "STOPPED"];

/**
 * A server's actions with their dialogs (D-0210): stopping asks first, killing wants the server's name typed, pushing
 * its files makes a new template version. The servers list and a server's page share them.
 */
export function useServerActions(): {
  actionsFor: (server: ServerRef) => MenuGroup[];
  /** Those of the named actions that `can` allows, as menu items. */
  itemsFor: (server: ServerRef, actions: readonly ServerAction[]) => MenuItem[];
  open: (action: ServerAction, server: ServerRef) => void;
  /** Whether the user may do it and a server in this state would do anything about it. */
  can: (action: ServerAction, server: ServerRef) => boolean;
  /** Whether the user commands servers at all. */
  mayCommand: boolean;
  dialogs: ReactNode;
} {
  const { t } = useTranslation("web");
  const client = useQueryClient();
  const backendGroupIds = useBackendGroupIds();
  const mayCommand = useCan("servers:command");
  const mayMove = useCan("players:write");
  const mayPush = useCan("templates:write");
  const may: Record<ServerAction, boolean> = {
    command: mayCommand,
    stop: mayCommand,
    kill: mayCommand,
    move: mayMove,
    kick: mayMove,
    push: mayPush,
  };
  const can = (action: ServerAction, { state }: ServerRef): boolean =>
    may[action] &&
    (action === "kill" ||
      (action === "stop"
        ? !ENDING.includes(state)
        : IN_SERVICE.includes(state)));
  const pending = usePendingAction<ServerAction, ServerRef>();
  const refresh = () =>
    invalidatePaths(client, [
      getServerListQueryKey()[0],
      getOverviewGetQueryKey()[0],
    ]);
  const stop = useServerStop({ mutation: { onSettled: refresh } });
  const kill = useServerKill({ mutation: { onSettled: refresh } });
  const push = useServerPushTemplate();
  const name = pending.target?.displayName ?? "";
  const sendStop = useSend(stop.mutateAsync, {
    done: t("servers.actions.stopping", { name }),
  });
  const sendKill = useSend(kill.mutateAsync, {
    done: t("servers.actions.killed", { name }),
  });
  const sendPush = useSend(push.mutateAsync, {
    done: t("servers.actions.pushing", { name }),
  });

  const { open, onOpenChange: close, isOpen } = pending;
  const itemsFor = (
    server: ServerRef,
    actions: readonly ServerAction[],
  ): MenuItem[] =>
    actions
      .filter((action) => can(action, server))
      .map((action) => ({
        label: t(`servers.actions.${action}`),
        icon: SERVER_ACTION_ICONS[action],
        danger: DANGEROUS.includes(action),
        inline: EVERYDAY.includes(action),
        onSelect: () => open(action, server),
      }));

  const actionsFor = (server: ServerRef): MenuGroup[] => [
    itemsFor(server, ["command", "move"]),
    itemsFor(server, ["push"]),
    itemsFor(server, ["stop", "kick", "kill"]),
  ];

  const server = pending.target;

  const dialogs =
    server === undefined ? null : (
      <>
        <ConfirmDialog
          open={isOpen("stop")}
          onOpenChange={close}
          title={t("servers.confirm.stopTitle", { name })}
          description={
            server.groupType === "PROXY"
              ? t("servers.confirm.stopProxy")
              : t("servers.confirm.stopDescription")
          }
          confirmLabel={t("servers.actions.stop")}
          danger
          onConfirm={() => sendStop({ id: server.id })}
        />
        <ConfirmDialog
          open={isOpen("kill")}
          onOpenChange={close}
          title={t("servers.confirm.killTitle", { name })}
          description={t("servers.confirm.killDescription")}
          confirmLabel={t("servers.actions.kill")}
          typedName={name}
          onConfirm={() => sendKill({ id: server.id })}
        />
        <ConfirmDialog
          open={isOpen("push")}
          onOpenChange={close}
          title={t("servers.confirm.pushTitle", { name })}
          description={
            server.groupType === "STATIC"
              ? t("servers.confirm.pushStatic", { group: server.groupId })
              : t("servers.confirm.pushDynamic", { group: server.groupId })
          }
          confirmLabel={t("servers.actions.push")}
          onConfirm={() => sendPush({ id: server.id })}
        />
        <MovePlayersDialog
          open={isOpen("move")}
          onOpenChange={close}
          server={{ id: server.id, name, groupId: server.groupId }}
          groupIds={backendGroupIds}
        />
        <KickPlayersDialog
          open={isOpen("kick")}
          onOpenChange={close}
          server={{ id: server.id, name }}
        />
        <CommandDialog
          open={isOpen("command")}
          onOpenChange={close}
          target={{ kind: "server", id: server.id, name }}
        />
      </>
    );
  return { actionsFor, itemsFor, open, can, mayCommand, dialogs };
}

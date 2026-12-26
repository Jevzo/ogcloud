import type { ServerViewGroupType, ServerViewState } from "@ogcloud/api-client";
import {
  getOverviewGetQueryKey,
  getServerListQueryKey,
  useServerKill,
  useServerPushTemplate,
  useServerStop,
} from "@ogcloud/api-client/react";
import {
  ConfirmDialog,
  type MenuItem,
  type RowActions,
  useToast,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import {
  ArrowRightLeft,
  ArrowUpRight,
  LogOut,
  type LucideIcon,
  OctagonX,
  Square,
  SquareTerminal,
  Upload,
} from "lucide-react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useConfirmFailure } from "../../errors.ts";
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

// Only these have players, a console and files to push.
const IN_SERVICE: readonly ServerViewState[] = ["RUNNING", "DRAINING"];
const ENDING: readonly ServerViewState[] = ["STOPPING", "STOPPED"];

/**
 * A server's actions with their dialogs (D-0210): stopping asks first, killing wants the server's name typed, pushing
 * its files makes a new template version. The servers list and a server's page share them.
 */
export function useServerActions(): {
  actionsFor: (server: ServerRef) => RowActions;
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
  const toast = useToast();
  const keepOpen = useConfirmFailure();
  const navigate = useNavigate();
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

  const { open, onOpenChange: close, isOpen } = pending;
  const allowed = (server: ServerRef, actions: readonly ServerAction[]) =>
    actions.filter((action) => can(action, server));
  const lookOf = (action: ServerAction) => ({
    label: t(`servers.actions.${action}`),
    icon: SERVER_ACTION_ICONS[action],
  });
  const itemsFor = (
    server: ServerRef,
    actions: readonly ServerAction[],
  ): MenuItem[] =>
    allowed(server, actions).map((action) => ({
      ...lookOf(action),
      danger: DANGEROUS.includes(action),
      onSelect: () => open(action, server),
    }));

  const actionsFor = (server: ServerRef): RowActions => ({
    inline: allowed(server, ["move", "stop"]).map((action) => ({
      ...lookOf(action),
      onPress: () => open(action, server),
    })),
    menu: [
      [
        {
          label: t("servers.actions.open"),
          icon: ArrowUpRight,
          onSelect: () =>
            navigate({
              to: "/servers/$serverId",
              params: { serverId: server.id },
            }),
        },
        ...itemsFor(server, ["command", "move"]),
      ],
      itemsFor(server, ["push"]),
      itemsFor(server, ["stop", "kick", "kill"]),
    ].filter((group) => group.length > 0),
  });

  const server = pending.target;
  const name = server?.displayName ?? "";
  const confirmed =
    (message: string) =>
    (call: Promise<unknown>): Promise<void> =>
      call.then(() => toast({ message }), keepOpen);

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
          onConfirm={() =>
            confirmed(t("servers.actions.stopping", { name }))(
              stop.mutateAsync({ id: server.id }),
            )
          }
        />
        <ConfirmDialog
          open={isOpen("kill")}
          onOpenChange={close}
          title={t("servers.confirm.killTitle", { name })}
          description={t("servers.confirm.killDescription")}
          confirmLabel={t("servers.actions.kill")}
          typedName={name}
          onConfirm={() =>
            confirmed(t("servers.actions.killed", { name }))(
              kill.mutateAsync({ id: server.id }),
            )
          }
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
          onConfirm={() =>
            confirmed(t("servers.actions.pushing", { name }))(
              push.mutateAsync({ id: server.id }),
            )
          }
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

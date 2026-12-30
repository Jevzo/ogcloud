import type { PlayerView } from "@ogcloud/api-client";
import type { MenuGroup, MenuItem } from "@ogcloud/ui";
import { ArrowRightLeft, Crown, Gavel, type LucideIcon } from "lucide-react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { usePendingAction } from "../../pending-action.ts";
import { useCan } from "../../permissions.ts";
import { useBackendGroupIds } from "../groups/group-ids.ts";
import { PunishDialog } from "../moderation/punish-dialog.tsx";
import { usePunishmentRights } from "../moderation/punishment-rights.ts";
import { usePrivacyActions } from "../privacy/privacy-actions.tsx";
import { RankDialog } from "./rank-dialog.tsx";
import { TransferDialog } from "./transfer-dialog.tsx";

/** What the actions need to know about a player. */
export interface PlayerRef {
  uuid: string;
  name: string;
  permissionGroupId: string;
  online: boolean;
  /** Where an online player is, if on a server yet. */
  serverId: string | undefined;
}

export const refOf = ({
  uuid,
  name,
  permissionGroupId,
  session,
}: PlayerView): PlayerRef => ({
  uuid,
  name,
  permissionGroupId,
  online: session != null,
  serverId: session?.serverId ?? undefined,
});

export type PlayerAction = "rank" | "transfer" | "punish";

/**
 * A player's actions with their dialogs: a rank with an end, a move, a punishment (D-0210, D-0364), and what can be done
 * with their data (D-0049). [onErased] runs once that is gone, such as to leave their page.
 */
export function usePlayerActions(onErased?: () => void): {
  actionsFor: (player: PlayerRef) => MenuGroup[];
  /** The less frequent ones, which stand in the menu only. */
  moreFor: (player: PlayerRef) => MenuItem[];
  open: (action: PlayerAction, player: PlayerRef) => void;
  can: {
    move: boolean;
    rank: boolean;
    /** Whether anything can be given to them now: who is offline cannot be kicked. */
    punish: (player: Pick<PlayerRef, "online">) => boolean;
  };
  dialogs: ReactNode;
} {
  const { t } = useTranslation("web");
  // A rank is chosen from all of them, so giving one needs to read them too.
  const readsRanks = useCan("permissions:read");
  const writesRanks = useCan("permissions:write");
  const { kindsFor } = usePunishmentRights();
  const can = {
    move: useCan("players:write"),
    rank: readsRanks && writesRanks,
    punish: (player: Pick<PlayerRef, "online">) => kindsFor(player).length > 0,
  };
  const groupIds = useBackendGroupIds();
  const pending = usePendingAction<PlayerAction, PlayerRef>();
  const privacy = usePrivacyActions(onErased);

  const item = (
    action: PlayerAction,
    icon: LucideIcon,
    player: PlayerRef,
  ): MenuItem => ({
    label: t(`players.actions.${action}`),
    icon,
    inline: true,
    onSelect: () => pending.open(action, player),
  });
  const moreFor = ({ uuid, name, online }: PlayerRef) =>
    privacy.itemsFor({ kind: "player", id: uuid, name, online });
  const actionsFor = (player: PlayerRef): MenuGroup[] => [
    [
      ...(can.move && player.online
        ? [item("transfer", ArrowRightLeft, player)]
        : []),
      ...(can.rank ? [item("rank", Crown, player)] : []),
    ],
    can.punish(player)
      ? [{ ...item("punish", Gavel, player), danger: true }]
      : [],
    moreFor(player),
  ];

  const player = pending.target;
  const dialogs = (
    <>
      {privacy.dialogs}
      {player === undefined ? null : (
        <>
          <RankDialog
            key={`rank-${player.uuid}`}
            open={pending.isOpen("rank")}
            onOpenChange={pending.onOpenChange}
            player={player}
          />
          <TransferDialog
            key={`transfer-${player.uuid}`}
            open={pending.isOpen("transfer")}
            onOpenChange={pending.onOpenChange}
            player={player}
            groupIds={groupIds}
          />
          <PunishDialog
            key={`punish-${player.uuid}`}
            open={pending.isOpen("punish")}
            onOpenChange={pending.onOpenChange}
            player={player}
          />
        </>
      )}
    </>
  );
  return { actionsFor, moreFor, open: pending.open, can, dialogs };
}

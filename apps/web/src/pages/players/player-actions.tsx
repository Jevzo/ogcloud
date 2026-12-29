import type { RowActions } from "@ogcloud/ui";
import { useNavigate } from "@tanstack/react-router";
import { ArrowRightLeft, ArrowUpRight, Crown, Gavel } from "lucide-react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { usePendingAction } from "../../pending-action.ts";
import { useCan } from "../../permissions.ts";
import { useBackendGroupIds } from "../groups/group-ids.ts";
import { PunishDialog } from "../moderation/punish-dialog.tsx";
import { usePunishmentRights } from "../moderation/punishment-rights.ts";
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

export type PlayerAction = "rank" | "transfer" | "punish";

/** A player's actions with their dialogs: a rank with an end, a move, a punishment (D-0210, D-0364). */
export function usePlayerActions(): {
  actionsFor: (player: PlayerRef) => RowActions;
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
  const navigate = useNavigate();
  // A rank is chosen from the permission groups, so giving one needs to read them too.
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

  const actionsFor = (player: PlayerRef): RowActions => {
    const transfer = {
      label: t("players.actions.transfer"),
      icon: ArrowRightLeft,
      onPress: () => pending.open("transfer", player),
    };
    const rank = {
      label: t("players.actions.rank"),
      icon: Crown,
      onPress: () => pending.open("rank", player),
    };
    const everyday = [
      ...(can.move && player.online ? [transfer] : []),
      ...(can.rank ? [rank] : []),
    ];
    return {
      ...(everyday.length === 0 ? {} : { inline: everyday }),
      menu: [
        [
          {
            label: t("players.actions.open"),
            icon: ArrowUpRight,
            onSelect: () =>
              navigate({
                to: "/players/$playerId",
                params: { playerId: player.uuid },
              }),
          },
        ],
        ...(everyday.length === 0
          ? []
          : [everyday.map((item) => ({ ...item, onSelect: item.onPress }))]),
        ...(can.punish(player)
          ? [
              [
                {
                  label: t("players.actions.punish"),
                  icon: Gavel,
                  danger: true,
                  onSelect: () => pending.open("punish", player),
                },
              ],
            ]
          : []),
      ],
    };
  };

  const player = pending.target;
  const dialogs =
    player === undefined ? null : (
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
    );
  return { actionsFor, open: pending.open, can, dialogs };
}

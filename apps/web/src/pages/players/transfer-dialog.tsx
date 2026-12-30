import { usePlayerTransfer } from "@ogcloud/api-client/react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { MoveDialog } from "./move-dialog.tsx";

interface TransferDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  player: { uuid: string; name: string; serverId: string | undefined };
  groupIds: readonly string[];
}

/** Moves one player to a group or to one server. */
export function TransferDialog({
  open,
  onOpenChange,
  player,
  groupIds,
}: TransferDialogProps) {
  const { t } = useTranslation("web");
  const transfer = useSend(usePlayerTransfer().mutateAsync, {
    record: () => player.name,
    done: t("players.transfer.done", { name: player.name }),
  });

  return (
    <MoveDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("players.transfer.title", { name: player.name })}
      description={t("players.transfer.description")}
      submitLabel={t("players.transfer.submit")}
      groupIds={groupIds}
      fromServerId={player.serverId}
      onMove={(to) => transfer({ uuid: player.uuid, data: to })}
    />
  );
}

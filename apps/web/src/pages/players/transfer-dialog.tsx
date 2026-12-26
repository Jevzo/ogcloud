import { usePlayerTransfer } from "@ogcloud/api-client/react";
import { useToast } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { useFailureToast } from "../../errors.ts";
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
  const toast = useToast();
  const failed = useFailureToast();
  const transfer = usePlayerTransfer();

  return (
    <MoveDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("players.transfer.title", { name: player.name })}
      description={t("players.transfer.description")}
      submitLabel={t("players.transfer.submit")}
      groupIds={groupIds}
      fromServerId={player.serverId}
      busy={transfer.isPending}
      onMove={(to) =>
        transfer.mutate(
          { uuid: player.uuid, data: to },
          {
            onSuccess: () => {
              toast({
                message: t("players.transfer.done", { name: player.name }),
              });
              onOpenChange(false);
            },
            onError: failed,
          },
        )
      }
    />
  );
}

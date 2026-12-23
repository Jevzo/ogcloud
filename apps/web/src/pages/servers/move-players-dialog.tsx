import { useServerTransferAll } from "@ogcloud/api-client/react";
import { useToast } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { useFailureToast } from "../../errors.ts";
import { MoveDialog } from "../players/move-dialog.tsx";

interface MovePlayersDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  server: { id: string; name: string; groupId: string };
  groupIds: readonly string[];
}

/** Sends everyone on a server to another group or to one other server. */
export function MovePlayersDialog({
  open,
  onOpenChange,
  server,
  groupIds,
}: MovePlayersDialogProps) {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  const move = useServerTransferAll();

  return (
    <MoveDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("servers.move.title", { name: server.name })}
      description={t("servers.move.description")}
      submitLabel={t("servers.move.submit")}
      groupIds={groupIds.filter((id) => id !== server.groupId)}
      fromServerId={server.id}
      busy={move.isPending}
      onMove={(to, target) =>
        move.mutate(
          { id: server.id, data: to },
          {
            onSuccess: () => {
              toast({
                message: t("servers.move.done", { name: server.name, target }),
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

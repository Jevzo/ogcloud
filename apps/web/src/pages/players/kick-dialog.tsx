import { usePlayerTransfer } from "@ogcloud/api-client/react";
import { useToast } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { useFailureToast } from "../../errors.ts";
import { KickMessageDialog } from "./kick-message-dialog.tsx";

interface KickDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  player: { uuid: string; name: string };
}

/** Disconnects a player with a message; they can join again. */
export function KickDialog({ open, onOpenChange, player }: KickDialogProps) {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  const kick = usePlayerTransfer();

  return (
    <KickMessageDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("players.kick.title", { name: player.name })}
      description={t("players.kick.description")}
      submitLabel={t("players.kick.submit")}
      busy={kick.isPending}
      onKick={(kickMessage) =>
        kick.mutate(
          { uuid: player.uuid, data: { kickMessage } },
          {
            onSuccess: () => {
              toast({ message: t("players.kick.done", { name: player.name }) });
              onOpenChange(false);
            },
            onError: failed,
          },
        )
      }
    />
  );
}

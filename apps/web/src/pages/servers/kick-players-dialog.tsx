import { useServerTransferAll } from "@ogcloud/api-client/react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { KickMessageDialog } from "../players/kick-message-dialog.tsx";

interface KickPlayersDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  server: { id: string; name: string };
}

/** Disconnects everyone on a server with a message; they can join again. */
export function KickPlayersDialog({
  open,
  onOpenChange,
  server,
}: KickPlayersDialogProps) {
  const { t } = useTranslation("web");
  const kick = useSend(useServerTransferAll().mutateAsync, {
    done: t("servers.kick.done", { name: server.name }),
  });

  return (
    <KickMessageDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("servers.kick.title", { name: server.name })}
      description={t("servers.kick.description")}
      submitLabel={t("servers.kick.submit")}
      onKick={(kickMessage) => kick({ id: server.id, data: { kickMessage } })}
    />
  );
}

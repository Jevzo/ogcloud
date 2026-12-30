import { useServerTransferAll } from "@ogcloud/api-client/react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { type Destination, MoveDialog } from "../players/move-dialog.tsx";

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
  const move = useServerTransferAll();
  const send = useSend(
    ({ to }: { to: Destination; target: string }) =>
      move.mutateAsync({ id: server.id, data: to }),
    {
      record: () => server.name,
      done: (_, { target }) =>
        t("servers.move.done", { name: server.name, target }),
    },
  );

  return (
    <MoveDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("servers.move.title", { name: server.name })}
      description={t("servers.move.description")}
      submitLabel={t("servers.move.submit")}
      groupIds={groupIds.filter((id) => id !== server.groupId)}
      fromServerId={server.id}
      onMove={(to, target) => send({ to, target })}
    />
  );
}

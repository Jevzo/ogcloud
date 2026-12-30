import { useGroupGet } from "@ogcloud/api-client/react";
import { ConfirmDialog, type Press } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { useFormat } from "../../format.ts";
import { useCan } from "../../permissions.ts";
import type { ServerRef } from "./server-actions.tsx";

interface StopDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  server: ServerRef;
  onConfirm: Press;
}

/** Asks before a server stops, and says how long its players have, which is the group's to set. */
export function StopDialog({
  open,
  onOpenChange,
  server,
  onConfirm,
}: StopDialogProps) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const canReadGroups = useCan("groups:read");
  const group = useGroupGet(server.groupId, {
    query: { enabled: open && canReadGroups },
  });
  const seconds = group.data?.data.settings.drainTimeoutSeconds;
  const kind = server.groupType === "PROXY" ? "proxy" : "backend";
  const time =
    seconds === undefined ? "unknown" : seconds === 0 ? "atOnce" : "drain";
  return (
    <ConfirmDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("servers.confirm.stopTitle", { name: server.displayName })}
      description={t(`servers.confirm.stop.${kind}.${time}`, {
        time: format.duration(seconds ?? 0),
      })}
      confirmLabel={t("servers.actions.stop")}
      danger
      onConfirm={onConfirm}
    />
  );
}

import { Button, ConfirmDialog } from "@ogcloud/ui";
import { Construction, Play } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { useSetNetworkMaintenance } from "./set-maintenance.ts";

/** Starts network maintenance after asking, or ends it. */
export function MaintenanceButton({ maintenance }: { maintenance: boolean }) {
  const { t } = useTranslation("web");
  const [asking, setAsking] = useState(false);
  const send = useSend(useSetNetworkMaintenance(), {
    done: (_, enabled) =>
      t(enabled ? "network.maintenance.started" : "network.maintenance.ended"),
  });
  return (
    <>
      <Button
        icon={maintenance ? Play : Construction}
        data-skeleton=""
        onClick={() => (maintenance ? send(false) : setAsking(true))}
      >
        {t(
          maintenance ? "network.maintenance.end" : "network.maintenance.start",
        )}
      </Button>
      <ConfirmDialog
        open={asking}
        onOpenChange={setAsking}
        title={t("network.maintenance.title")}
        description={t("network.maintenance.description")}
        confirmLabel={t("network.maintenance.start")}
        danger
        onConfirm={() => send(true)}
      />
    </>
  );
}

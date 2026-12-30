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
      t(enabled ? "overview.maintenanceStarted" : "overview.maintenanceEnded"),
  });
  return (
    <>
      <Button
        icon={maintenance ? Play : Construction}
        data-skeleton=""
        onClick={() => (maintenance ? send(false) : setAsking(true))}
      >
        {t(
          maintenance ? "overview.endMaintenance" : "overview.startMaintenance",
        )}
      </Button>
      <ConfirmDialog
        open={asking}
        onOpenChange={setAsking}
        title={t("overview.maintenanceTitle")}
        description={t("overview.maintenanceDescription")}
        confirmLabel={t("overview.startMaintenance")}
        danger
        onConfirm={() => send(true)}
      />
    </>
  );
}

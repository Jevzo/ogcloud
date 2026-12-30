import {
  getModerationSettingGetQueryKey,
  getNetworkGetQueryKey,
  getOverviewGetQueryKey,
  useNetworkSetMaintenanceHook,
} from "@ogcloud/api-client/react";
import { Button, ConfirmDialog } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { Construction, Play } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { invalidatePaths } from "../../queries.ts";

/** Starts network maintenance after asking, or ends it, and leaves every other setting alone (D-0331). */
export function MaintenanceButton({ maintenance }: { maintenance: boolean }) {
  const { t } = useTranslation("web");
  const client = useQueryClient();
  const setMaintenance = useNetworkSetMaintenanceHook();
  const [asking, setAsking] = useState(false);
  const send = useSend(
    (enabled: boolean) =>
      setMaintenance({ enabled }).finally(() =>
        invalidatePaths(client, [
          getNetworkGetQueryKey()[0],
          // One record with the network's settings, so one version.
          getModerationSettingGetQueryKey()[0],
          getOverviewGetQueryKey()[0],
        ]),
      ),
    {
      done: (_, enabled) =>
        t(
          enabled ? "overview.maintenanceStarted" : "overview.maintenanceEnded",
        ),
    },
  );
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
        onConfirm={() => send(true)}
      />
    </>
  );
}

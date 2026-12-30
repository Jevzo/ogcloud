import {
  getModerationSettingGetQueryKey,
  getNetworkGetQueryKey,
  getOverviewGetQueryKey,
  useNetworkSetMaintenanceHook,
} from "@ogcloud/api-client/react";
import { useQueryClient } from "@tanstack/react-query";
import { invalidatePaths } from "../../queries.ts";

/** Switches network maintenance and leaves every other setting alone (D-0331). */
export function useSetNetworkMaintenance() {
  const client = useQueryClient();
  const setMaintenance = useNetworkSetMaintenanceHook();
  return (enabled: boolean) =>
    setMaintenance({ enabled }).finally(() =>
      invalidatePaths(client, [
        getNetworkGetQueryKey()[0],
        // One record with the network's settings, so one version.
        getModerationSettingGetQueryKey()[0],
        getOverviewGetQueryKey()[0],
      ]),
    );
}

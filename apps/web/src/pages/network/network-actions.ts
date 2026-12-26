import {
  getNetworkGetQueryKey,
  getOverviewGetQueryKey,
  useNetworkSetMaintenanceHook,
} from "@ogcloud/api-client/react";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { invalidatePaths } from "../../queries.ts";

/** Turns network maintenance on or off and leaves every other setting alone (D-0331). */
export function useNetworkMaintenance() {
  const setMaintenance = useNetworkSetMaintenanceHook();
  const client = useQueryClient();
  return useMutation({
    mutationFn: (enabled: boolean) => setMaintenance({ enabled }),
    onSettled: () =>
      invalidatePaths(client, [
        getNetworkGetQueryKey()[0],
        getOverviewGetQueryKey()[0],
      ]),
  });
}

import type { GroupViewType } from "@ogcloud/api-client";
import { useNetworkGet } from "@ogcloud/api-client/react";
import { useCan } from "../../permissions.ts";

/**
 * What a group's maintenance does to its players, as the texts tell it: a proxy's lose their connection, the default
 * group's have nowhere to go, all others go to the default group. Unknown to a role that may not read the network.
 */
export type MaintenanceEffect = "default" | "proxy" | "other" | "unknown";

export function useMaintenanceEffect(
  group: { id: string; type: GroupViewType } | undefined,
): MaintenanceEffect {
  const canRead = useCan("network:read");
  const network = useNetworkGet({
    query: { enabled: canRead && group !== undefined },
  });
  const defaultGroup = network.data?.data.settings.defaultGroupId;
  if (group?.type === "PROXY") return "proxy";
  if (group === undefined || defaultGroup === undefined) return "unknown";
  return group.id === defaultGroup ? "default" : "other";
}

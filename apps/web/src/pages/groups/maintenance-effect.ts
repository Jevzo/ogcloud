import type { GroupOverview } from "@ogcloud/api-client";
import { useDefaultGroupId } from "./group-ids.ts";

/**
 * What a group's maintenance does to its players, as the texts tell it: a proxy's lose their connection, the default
 * group's have nowhere to go, all others go to the default group. Unknown to a role that may not read the network.
 */
export type MaintenanceEffect = "default" | "proxy" | "other" | "unknown";

export function useMaintenanceEffect(): (
  group: Pick<GroupOverview, "id" | "type"> | undefined,
) => MaintenanceEffect {
  const defaultGroup = useDefaultGroupId();
  return (group) => {
    if (group?.type === "PROXY") return "proxy";
    if (group === undefined || defaultGroup === undefined) return "unknown";
    return group.id === defaultGroup ? "default" : "other";
  };
}

import type { GroupViewType } from "@ogcloud/api-client";
import { useGroupList, useOverviewGet } from "@ogcloud/api-client/react";
import { useCan } from "../../permissions.ts";

/** Every group, from the list or, for a role that may not read it, from the overview. */
function useGroupTypes(): readonly { id: string; type: GroupViewType }[] {
  const canReadGroups = useCan("groups:read");
  const canReadOverview = useCan("overview:read");
  const groups = useGroupList({ query: { enabled: canReadGroups } });
  const overview = useOverviewGet({
    query: { enabled: !canReadGroups && canReadOverview },
  });
  return groups.data?.data ?? overview.data?.data.groups ?? [];
}

export function useGroupIds(): string[] {
  return useGroupTypes().map((group) => group.id);
}

/** The groups players can be sent to and NPCs can stand in: every group but proxies. */
export function useBackendGroupIds(): string[] {
  return useGroupTypes()
    .filter((group) => group.type !== "PROXY")
    .map((group) => group.id);
}

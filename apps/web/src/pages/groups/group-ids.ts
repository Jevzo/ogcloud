import type { GroupViewType } from "@ogcloud/api-client";
import {
  useGroupList,
  useNetworkGet,
  useOverviewGet,
} from "@ogcloud/api-client/react";
import type { SelectOption } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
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

/** The group where players land; nothing for a role that may not read the network. */
export function useDefaultGroupId(): string | undefined {
  const network = useNetworkGet({
    query: { enabled: useCan("network:read") },
  });
  return network.data?.data.settings.defaultGroupId;
}

interface GroupChoice {
  options: readonly SelectOption<string>[];
  placeholder: string;
  empty: string | undefined;
}

/** [groupIds] to choose from in a select, which names the missing right where the role sees none of them (D-0092). */
export function useGroupChoice(groupIds: readonly string[]): GroupChoice {
  const { t } = useTranslation("web");
  const canRead = [useCan("groups:read"), useCan("overview:read")];
  return {
    options: groupIds.map((id) => ({ value: id, label: id })),
    placeholder: t("servers.request.pickGroup"),
    empty: canRead.includes(true) ? undefined : t("groups.unseen"),
  };
}

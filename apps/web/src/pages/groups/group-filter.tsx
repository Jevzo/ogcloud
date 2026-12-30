import { FilterBar, Select } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { useListFilters } from "../../list-filters.ts";

// No group id can be "*" (they are DNS labels), so it stands for every group.
export const ALL_GROUPS = "*";

/** The filters of a list that only its group narrows. */
export const GROUP_ONLY = { rest: { group: ALL_GROUPS } };
type GroupOnly = ReturnType<typeof useListFilters<(typeof GROUP_ONLY)["rest"]>>;

interface GroupFilterProps {
  groupIds: readonly string[];
  value: string;
  onValueChange: (groupId: string) => void;
}

/** Narrows a list to one group, or shows every group. */
export function GroupFilter({
  groupIds,
  value,
  onValueChange,
}: GroupFilterProps) {
  const { t } = useTranslation("web");
  // The address may name a group that is gone, or one this role may not list; the list is narrowed to it all the same.
  const named =
    value === ALL_GROUPS || groupIds.includes(value)
      ? groupIds
      : [...groupIds, value];
  return (
    <Select
      className="w-48"
      aria-label={t("servers.filters.group")}
      options={[
        { value: ALL_GROUPS, label: t("servers.filters.allGroups") },
        ...named.map((id) => ({ value: id, label: id })),
      ]}
      value={value}
      onValueChange={onValueChange}
    />
  );
}

/** The filter of a list of what stands in the worlds of groups, such as NPCs, and the group as its query takes it. */
export function useGroupRecords() {
  const list = useListFilters(GROUP_ONLY);
  const { group } = list.filters;
  return { list, query: group === ALL_GROUPS ? undefined : { groupId: group } };
}

/** The bar above a list that only its group narrows. */
export function GroupFilterBar({
  groupIds,
  list: { filters, set, active, clear },
}: {
  groupIds: readonly string[];
  list: GroupOnly;
}) {
  return (
    <FilterBar onClear={active ? clear : undefined}>
      <GroupFilter
        groupIds={groupIds}
        value={filters.group}
        onValueChange={(next) => set("group", next)}
      />
    </FilterBar>
  );
}

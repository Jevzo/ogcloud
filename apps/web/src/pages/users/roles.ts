import type { UserView } from "@ogcloud/api-client";
import { useRoleList } from "@ogcloud/api-client/react";
import { useMemo } from "react";
import { useCan } from "../../permissions.ts";

/** What each role allows, and the roles to choose from; both stay empty without `roles:read`. */
export function useRoles(): {
  permissionsOf: (roleId: string) => readonly string[];
  options: { value: string; label: string }[];
} {
  const roles = useRoleList({ query: { enabled: useCan("roles:read") } }).data
    ?.data;
  return useMemo(() => {
    const list = roles ?? [];
    return {
      permissionsOf: (roleId) =>
        list.find((role) => role.id === roleId)?.permissions ?? [],
      options: list.map((role) => ({ value: role.id, label: role.name })),
    };
  }, [roles]);
}

/** The roles these users hold, by name: what a list of them can be narrowed to. */
export function rolesOf(
  users: readonly UserView[],
): { value: string; label: string }[] {
  const names = new Map(
    users.map(({ roleId, roleName }) => [roleId, roleName]),
  );
  return [...names]
    .map(([value, label]) => ({ value, label }))
    .sort((a, b) => a.label.localeCompare(b.label, "en"));
}

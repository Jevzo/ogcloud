import { useRoleList } from "@ogcloud/api-client/react";
import { useMemo } from "react";
import { useCan } from "../../permissions.ts";

/** Roles by id for readers of roles; without `roles:read` the ids stand in, and no permissions are known. */
export function useRoleNames(): {
  nameOf: (roleId: string) => string;
  permissionsOf: (roleId: string) => readonly string[];
  options: { value: string; label: string }[];
} {
  const canRead = useCan("roles:read");
  const roles = useRoleList({ query: { enabled: canRead } }).data?.data;
  return useMemo(() => {
    const list = roles ?? [];
    const find = (roleId: string) => list.find((role) => role.id === roleId);
    return {
      nameOf: (roleId) => find(roleId)?.name ?? roleId,
      permissionsOf: (roleId) => find(roleId)?.permissions ?? [],
      options: list.map((role) => ({ value: role.id, label: role.name })),
    };
  }, [roles]);
}

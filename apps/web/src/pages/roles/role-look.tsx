import type { RoleView } from "@ogcloud/api-client";
import { getRoleListQueryKey, useRoleDelete } from "@ogcloud/api-client/react";
import { Badge } from "@ogcloud/ui";
import { KeyRound, Lock } from "lucide-react";
import { useTranslation } from "react-i18next";
import { useDeleteRecord } from "../../delete-action.tsx";

/** Whether OgCloud brings the role, which nobody can change, or an owner made it. */
export function RoleBadge({ role }: { role: RoleView }) {
  const { t } = useTranslation("web");
  return role.builtIn ? (
    <Badge tone="neutral" icon={Lock}>
      {t("roles.builtIn")}
    </Badge>
  ) : (
    <Badge tone="neutral" icon={KeyRound}>
      {t("roles.custom")}
    </Badge>
  );
}

/** Deletes a role of the network's own; built-in ones stay (D-0089). */
export function useDeleteRole(onDeleted?: () => void) {
  const { t } = useTranslation("web");
  const remove = useRoleDelete();
  return useDeleteRecord<RoleView>({
    label: t("roles.detail.delete"),
    name: ({ name }) => name,
    description: t("roles.detail.deleteDescription"),
    remove: ({ id }) => remove.mutateAsync({ id }),
    listPaths: [getRoleListQueryKey()[0]],
    onDeleted,
  });
}

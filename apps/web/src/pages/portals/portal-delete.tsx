import type { PortalView } from "@ogcloud/api-client";
import {
  getPortalListQueryKey,
  usePortalDelete,
} from "@ogcloud/api-client/react";
import { useTranslation } from "react-i18next";
import { useDeleteRecord } from "../../delete-action.tsx";

/** Deleting a portal takes it off every server of its group for good, so its name is typed first (D-0210). */
export function useDeletePortal(onDeleted?: () => void) {
  const { t } = useTranslation("web");
  const remove = usePortalDelete();
  return useDeleteRecord<PortalView>({
    label: t("portals.delete.action"),
    description: t("portals.delete.description"),
    name: ({ settings }) => settings.name,
    remove: ({ id }) => remove.mutateAsync({ id }),
    listPaths: [getPortalListQueryKey()[0]],
    onDeleted,
  });
}

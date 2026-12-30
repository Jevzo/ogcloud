import type { NpcView } from "@ogcloud/api-client";
import { getNpcListQueryKey, useNpcDelete } from "@ogcloud/api-client/react";
import { useTranslation } from "react-i18next";
import { useDeleteRecord } from "../../delete-action.tsx";

// NPCs have no name; the start of their id is what the confirmation asks for.
const SHORT_ID = 8;

/** Deleting an NPC takes it off every server of its group for good, so its id is typed first (D-0210). */
export function useDeleteNpc(onDeleted?: () => void) {
  const { t } = useTranslation("web");
  const remove = useNpcDelete();
  return useDeleteRecord<NpcView>({
    label: t("npcs.delete.action"),
    description: t("npcs.delete.description"),
    name: ({ id }) => id.slice(0, SHORT_ID),
    remove: ({ id }) => remove.mutateAsync({ id }),
    listPaths: [getNpcListQueryKey()[0]],
    onDeleted,
  });
}

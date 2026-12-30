import type { NpcView } from "@ogcloud/api-client";
import { getNpcListQueryKey, useNpcDelete } from "@ogcloud/api-client/react";
import { useTranslation } from "react-i18next";
import { useDeleteRecord } from "../../delete-action.tsx";
import { placeOf } from "../../place.ts";

/** Deleting an NPC takes it off every server of its group for good, so what it goes by is typed first (D-0210). */
export function useDeleteNpc(
  nameOf: (npc: NpcView) => string,
  onDeleted?: () => void,
) {
  const { t } = useTranslation("web");
  const remove = useNpcDelete();
  return useDeleteRecord<NpcView>({
    label: t("npcs.delete.action"),
    // Two may have the same title, so this says which one goes.
    description: ({ settings: { groupId, location } }) =>
      t("npcs.delete.description", { group: groupId, at: placeOf(location) }),
    name: nameOf,
    remove: ({ id }) => remove.mutateAsync({ id }),
    listPaths: [getNpcListQueryKey()[0]],
    onDeleted,
  });
}

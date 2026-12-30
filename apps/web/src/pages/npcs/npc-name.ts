import type { NpcView } from "@ogcloud/api-client";
import { useCallback } from "react";
import { useTranslation } from "react-i18next";
import { coordinatesOf } from "../../place.ts";
import { usePlainTexts } from "../../texts.ts";

/**
 * What NPCs go by, who have no name of their own: the title as it reads in game, or where one without a title stands.
 * `pending` while the API still reads the titles; one that it cannot read goes by the title as it is written.
 */
export function useNpcNames(npcs: readonly NpcView[]): {
  nameOf: (npc: NpcView) => string;
  pending: boolean;
} {
  const { t } = useTranslation("web");
  const { plain, pending } = usePlainTexts(
    "NPC_TITLE",
    npcs.map((npc) => npc.settings.title),
  );
  const nameOf = useCallback(
    ({ settings: { title, location } }: NpcView) =>
      (plain[title] ?? title).replace(/\s+/g, " ").trim() ||
      t("npcs.untitled", { at: coordinatesOf(location) }),
    [plain, t],
  );
  return { nameOf, pending };
}

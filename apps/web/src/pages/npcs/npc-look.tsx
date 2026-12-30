import { minecraftColours, NametagPreview, PreviewFrame } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { GameChip } from "../../game-chip.tsx";
import { Look } from "../../look-card.tsx";
import { isBlank, spansOf, useTextPreview } from "../../texts.ts";

/** An NPC's title and subtitle as they float over it, with the samples the API fills in (D-0200). */
export function NpcLook({
  title,
  subtitle,
}: {
  title: string;
  subtitle: string;
}) {
  const { t } = useTranslation("web");
  const lines = [
    useTextPreview("NPC_TITLE", title),
    useTextPreview("NPC_SUBTITLE", subtitle),
  ];
  // Stands in until there is a text to show.
  const sample = [{ text: t("npcs.form.title"), color: minecraftColours.gray }];
  return (
    <Look>
      {(client) => {
        const drawn = lines
          .map((line) => spansOf(line, client))
          .filter((spans) => !isBlank(spans));
        return (
          <PreviewFrame label={t("npcs.look.over")}>
            <NametagPreview lines={drawn.length === 0 ? [sample] : drawn} />
          </PreviewFrame>
        );
      }}
    </Look>
  );
}

/** An NPC's title drawn small, for tables; without one that shows, what it goes by instead. */
export function NpcTitleChip({ title, name }: { title: string; name: string }) {
  const spans = spansOf(useTextPreview("NPC_TITLE", title));
  return isBlank(spans) ? name : <GameChip spans={spans} />;
}

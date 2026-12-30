import { NametagPreview, PreviewFrame } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { GameChip } from "../../game-chip.tsx";
import { Look } from "../../look-card.tsx";
import { spansOf, useTextPreview } from "../../texts.ts";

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
  return (
    <Look>
      {(client) => (
        <PreviewFrame label={t("npcs.look.over")}>
          <NametagPreview
            lines={lines
              .map((line) => spansOf(line, client))
              .filter((spans) => spans.length > 0)}
          />
        </PreviewFrame>
      )}
    </Look>
  );
}

/** An NPC's title drawn small, for tables. */
export function NpcTitleChip({ title }: { title: string }) {
  return <GameChip spans={spansOf(useTextPreview("NPC_TITLE", title))} />;
}

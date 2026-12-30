import type { PermissionGroupView, RankDisplayView } from "@ogcloud/api-client";
import {
  getPermissionGroupListQueryKey,
  usePermissionGroupDelete,
  usePermissionGroupList,
} from "@ogcloud/api-client/react";
import {
  Badge,
  ChatPreview,
  type GameSpan,
  minecraftColours,
  NametagPreview,
  PreviewFrame,
  TablistPreview,
} from "@ogcloud/ui";
import { Star } from "lucide-react";
import { useTranslation } from "react-i18next";
import { useDeleteRecord } from "../../delete-action.tsx";
import { GameChip } from "../../game-chip.tsx";
import { Look } from "../../look-card.tsx";
import { useCan } from "../../permissions.ts";
import { type Client, spansOf, useTextPreview } from "../../texts.ts";

// Ranks change rarely; one list serves every row.
const RANKS_STALE_MS = 60_000;

/**
 * What a rank is called and how it looks in game. A role that may not see ranks gets its id for a name and no look
 * (D-0378).
 */
export function useRank(id: string): {
  name: string;
  display: RankDisplayView | undefined;
} {
  const canRead = useCan("permissions:read");
  const ranks = usePermissionGroupList({
    query: { enabled: canRead, staleTime: RANKS_STALE_MS },
  });
  const settings = ranks.data?.data.find((rank) => rank.id === id)?.settings;
  return { name: settings?.name ?? id, display: settings?.display };
}

/** A rank's texts as the API draws them for one kind of client (D-0202); invalid texts draw as nothing. */
function useRankSpans(display: RankDisplayView) {
  const prefix = useTextPreview("CHAT_PREFIX", display.chatPrefix);
  const name = useTextPreview("NAME_FORMAT", display.nameFormat);
  const suffix = useTextPreview("CHAT_SUFFIX", display.chatSuffix);
  const tab = useTextPreview("TAB_PREFIX", display.tabPrefix);
  return (client?: Client) => ({
    prefix: spansOf(prefix, client),
    name: spansOf(name, client),
    suffix: spansOf(suffix, client),
    tab: spansOf(tab, client),
  });
}

const OTHERS: readonly (readonly GameSpan[])[] = [
  [{ text: "TestoThorsten", color: minecraftColours.gray }],
  [{ text: "kiwibear", color: minecraftColours.gray }],
  [{ text: "redstoneRita", color: minecraftColours.gray }],
];

/** How a rank looks in chat, in the tablist and over a player's head, on 1.16+ and on older clients (D-0200). */
export function RankLook({ display }: { display: RankDisplayView }) {
  const { t } = useTranslation("web");
  const spansFor = useRankSpans(display);
  const message: GameSpan[] = [
    { text: ": ", color: minecraftColours.gray },
    { text: t("permissions.look.message") },
  ];
  return (
    <Look>
      {(client) => {
        const { prefix, name, suffix, tab } = spansFor(client);
        return (
          <>
            <PreviewFrame label={t("permissions.look.chat")}>
              <ChatPreview
                lines={[[...prefix, ...name, ...suffix, ...message]]}
              />
            </PreviewFrame>
            <PreviewFrame label={t("permissions.look.tablist")}>
              <TablistPreview
                header={[
                  { text: "OgWars Network", color: minecraftColours.gold },
                ]}
                entries={[[...tab, ...name], ...OTHERS]}
                footer={[
                  { text: "1,284 online", color: minecraftColours.gray },
                ]}
              />
            </PreviewFrame>
            <PreviewFrame label={t("permissions.look.nametag")}>
              <NametagPreview lines={[[...tab, ...name]]} />
            </PreviewFrame>
          </>
        );
      }}
    </Look>
  );
}

/** A rank by its chat prefix, small, for a player's row; by its name where it has none, or none that is seen. */
export function RankPrefixChip({ id }: { id: string }) {
  const { name, display } = useRank(id);
  const spans = spansOf(
    useTextPreview("CHAT_PREFIX", display?.chatPrefix ?? ""),
  );
  return spans.every((span) => span.text.trim() === "") ? (
    <span className="text-text-2">{name}</span>
  ) : (
    <GameChip spans={spans} />
  );
}

/** A player's entry in the 1.16+ tablist: the rank's tab prefix and the player's name in its name format (D-0238). */
export function TablistEntryChip({
  display,
  name,
}: {
  display: RankDisplayView;
  name: string;
}) {
  const tab = useTextPreview("TAB_PREFIX", display.tabPrefix);
  const named = useTextPreview("NAME_FORMAT", display.nameFormat, { name });
  return <GameChip spans={[...spansOf(tab), ...spansOf(named)]} wraps />;
}

/** A rank's chat prefix and name in one line, small, for tables. */
export function RankChip({ display }: { display: RankDisplayView }) {
  const { prefix, name } = useRankSpans(display)();
  return <GameChip spans={[...prefix, ...name]} />;
}

/** The rank that everybody has who was given no other. */
export function DefaultBadge() {
  const { t } = useTranslation("web");
  return (
    <Badge tone="highlight" icon={Star}>
      {t("permissions.default")}
    </Badge>
  );
}

/** Deleting a rank hands whoever holds it the default one (D-0102). */
export function useDeletePermissionGroup(onDeleted?: () => void) {
  const { t } = useTranslation("web");
  const remove = usePermissionGroupDelete();
  return useDeleteRecord<PermissionGroupView>({
    label: t("permissions.detail.delete"),
    name: ({ settings }) => settings.name,
    description: t("permissions.detail.deleteDescription"),
    remove: ({ id }) => remove.mutateAsync({ id }),
    listPaths: [getPermissionGroupListQueryKey()[0]],
    onDeleted,
  });
}

import type {
  PermissionGroupView,
  RankDisplayView,
  TextPreview,
} from "@ogcloud/api-client";
import {
  getPermissionGroupListQueryKey,
  usePermissionGroupDelete,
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
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { type Client, ClientSwitch } from "../../client-switch.tsx";
import { useDeleteRecord } from "../../delete-action.tsx";
import { GameChip } from "../../game-chip.tsx";
import { useTextPreview } from "../../texts.ts";

/** A rank's texts as the API draws them for one kind of client (D-0202); invalid texts draw as nothing. */
function useRankSpans(display: RankDisplayView, client: Client) {
  const pick = (preview: { data?: TextPreview | undefined }) =>
    preview.data?.rendering?.[client] ?? [];
  return {
    prefix: pick(useTextPreview("CHAT_PREFIX", display.chatPrefix)),
    name: pick(useTextPreview("NAME_FORMAT", display.nameFormat)),
    suffix: pick(useTextPreview("CHAT_SUFFIX", display.chatSuffix)),
    tab: pick(useTextPreview("TAB_PREFIX", display.tabPrefix)),
  };
}

const OTHERS: readonly (readonly GameSpan[])[] = [
  [{ text: "TestoThorsten", color: minecraftColours.gray }],
  [{ text: "kiwibear", color: minecraftColours.gray }],
  [{ text: "redstoneRita", color: minecraftColours.gray }],
];

/** How a rank looks in chat, in the tablist and over a player's head, on 1.16+ and on older clients (D-0200). */
export function RankLook({ display }: { display: RankDisplayView }) {
  const { t } = useTranslation("web");
  const [client, setClient] = useState<Client>("modern");
  const spans = useRankSpans(display, client);
  const message: GameSpan[] = [
    { text: ": ", color: minecraftColours.gray },
    { text: t("permissions.look.message") },
  ];
  return (
    <div className="flex flex-col gap-3">
      <ClientSwitch value={client} onValueChange={setClient} />
      <PreviewFrame label={t("permissions.look.chat")}>
        <ChatPreview
          lines={[
            [...spans.prefix, ...spans.name, ...spans.suffix, ...message],
          ]}
        />
      </PreviewFrame>
      <PreviewFrame label={t("permissions.look.tablist")}>
        <TablistPreview
          header={[{ text: "OgWars Network", color: minecraftColours.gold }]}
          entries={[[...spans.tab, ...spans.name], ...OTHERS]}
          footer={[{ text: "1,284 online", color: minecraftColours.gray }]}
        />
      </PreviewFrame>
      <PreviewFrame label={t("permissions.look.nametag")}>
        <NametagPreview lines={[[...spans.tab, ...spans.name]]} />
      </PreviewFrame>
    </div>
  );
}

/** A rank's chat prefix alone, small, for a player's row; the group's id where the rank has none. */
export function RankPrefixChip({
  display,
  id,
}: {
  display: RankDisplayView;
  id: string;
}) {
  const preview = useTextPreview("CHAT_PREFIX", display.chatPrefix);
  const spans = preview.data?.rendering?.modern ?? [];
  return spans.every((span) => span.text.trim() === "") ? (
    <span className="text-text-2">{id}</span>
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
  return (
    <GameChip
      spans={[
        ...(tab.data?.rendering?.modern ?? []),
        ...(named.data?.rendering?.modern ?? []),
      ]}
      wraps
    />
  );
}

/** A rank's chat prefix and name in one line, small, for tables. */
export function RankChip({ display }: { display: RankDisplayView }) {
  const spans = useRankSpans(display, "modern");
  return <GameChip spans={[...spans.prefix, ...spans.name]} />;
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

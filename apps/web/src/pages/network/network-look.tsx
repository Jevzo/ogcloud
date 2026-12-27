import type {
  NetworkSettingsFields,
  TextPreview,
  TextSpanView,
} from "@ogcloud/api-client";
import {
  type GameSpan,
  minecraftColours,
  PreviewFrame,
  Segmented,
  ServerListPreview,
  TablistPreview,
} from "@ogcloud/ui";
import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { type Client, ClientSwitch } from "../../client-switch.tsx";
import { useFormat } from "../../format.ts";
import { useTextPreview } from "../../texts.ts";
import { iconSource } from "./server-icon.ts";

type State = "open" | "maintenance";

/** The part of the network's settings being read; its surface comes forward in the preview. */
export type LookFocus = "serverList" | "maintenance" | "tablist";

/** Breaks drawn spans into the lines their newlines start, as the server list shows a MOTD. */
function lines(spans: readonly TextSpanView[]): GameSpan[][] {
  const result: GameSpan[][] = [[]];
  for (const span of spans) {
    span.text.split("\n").forEach((part, index) => {
      if (index > 0) result.push([]);
      if (part !== "") result.at(-1)?.push({ ...span, text: part });
    });
  }
  return result;
}

const plain = (spans: readonly TextSpanView[]) =>
  spans.map((span) => span.text).join("");

const ENTRIES: readonly (readonly GameSpan[])[] = [
  [{ text: "mira", color: minecraftColours.gold }],
  [{ text: "TestoThorsten", color: minecraftColours.red }],
  [{ text: "kiwibear", color: minecraftColours.gray }],
  [{ text: "redstoneRita", color: minecraftColours.gray }],
];

interface NetworkLookProps {
  settings: NetworkSettingsFields;
  /** How many play now; undefined while unknown, or for a role that may not read it. */
  online: number | undefined;
  focus: LookFocus | null;
}

/** The network as players see it: its server list entry, open or in maintenance, and its tablist (D-0200). */
export function NetworkLook({ settings, online, focus }: NetworkLookProps) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const [client, setClient] = useState<Client>("modern");
  const [state, setState] = useState<State>(
    settings.maintenance ? "maintenance" : "open",
  );
  // Reading the server list or the maintenance texts shows the entry in that state (D-0231).
  useEffect(() => {
    if (focus === "serverList") setState("open");
    if (focus === "maintenance") setState("maintenance");
  }, [focus]);
  const maintenance = state === "maintenance";
  const unfocused = (surface: "serverList" | "tablist") =>
    focus !== null && (surface === "tablist") !== (focus === "tablist");
  const pick = (preview: { data?: TextPreview | undefined }) =>
    preview.data?.rendering?.[client] ?? [];
  const motd = pick(
    useTextPreview(
      maintenance ? "MAINTENANCE_MOTD" : "MOTD",
      maintenance ? settings.maintenanceMotd : settings.motd,
    ),
  );
  const version = pick(
    useTextPreview("MAINTENANCE_VERSION_NAME", settings.maintenanceVersionName),
  );
  const header = pick(useTextPreview("TABLIST_HEADER", settings.tablistHeader));
  const footer = pick(useTextPreview("TABLIST_FOOTER", settings.tablistFooter));

  return (
    <div className="flex flex-col gap-3">
      <div className="flex flex-wrap gap-2">
        <Segmented
          label={t("network.look.state")}
          options={[
            { value: "open", label: t("network.look.open") },
            { value: "maintenance", label: t("network.look.maintenance") },
          ]}
          value={state}
          onValueChange={setState}
        />
        <ClientSwitch value={client} onValueChange={setClient} />
      </div>
      <PreviewFrame
        label={t("network.look.serverList")}
        dimmed={unfocused("serverList")}
      >
        <ServerListPreview
          icon={iconSource(settings.serverIcon)}
          name={t("network.look.serverName")}
          motd={lines(motd)}
          players={
            maintenance
              ? plain(version)
              : `${online === undefined ? "?" : format.number(online)}/${format.number(settings.maxPlayers)}`
          }
        />
      </PreviewFrame>
      {settings.tablistEnabled ? (
        <PreviewFrame
          label={t("permissions.look.tablist")}
          dimmed={unfocused("tablist")}
        >
          <TablistPreview header={header} entries={ENTRIES} footer={footer} />
        </PreviewFrame>
      ) : null}
    </div>
  );
}

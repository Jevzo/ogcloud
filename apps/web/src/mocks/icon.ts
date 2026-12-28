import type { NetworkSettingsView } from "@ogcloud/api-client";
import mascot from "../assets/mascot-64.png?inline";
import { networkSettings } from "./fixtures.ts";

/** The network's settings with an icon, apart from the fixtures, since only Vite can read the picture. */
export const settingsWithIcon: NetworkSettingsView = {
  ...networkSettings,
  settings: {
    ...networkSettings.settings,
    serverIcon: mascot.slice(mascot.indexOf(",") + 1),
  },
};

import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";

/** What somebody wants to be told about a network (src-tauri/src/notices.rs). */
export interface Wishes {
  /** Off keeps the others as they are, for when it is switched on again. */
  on: boolean;
  alerts: boolean;
  failedJobs: boolean;
  reports: boolean;
  connection: boolean;
  downloads: boolean;
}

/** A network this computer knows (src-tauri/src/networks.rs). */
export interface Network {
  id: string;
  name: string;
  origin: string;
  wishes: Wishes;
}

/** How a network stands, in words for people (src-tauri/src/texts.rs). */
export interface Standing {
  state:
    | "connecting"
    | "signedOut"
    | "lost"
    | "online"
    | "maintenance"
    | "problems";
  text: string;
}

export interface ListedNetwork extends Network {
  standing: Standing;
}

/** What somebody chose for the app (src-tauri/src/settings.rs). */
export interface Settings {
  keepRunning: boolean;
}

export interface AllSettings extends Settings {
  startsWithComputer: boolean;
  /** The app's own. */
  version: string;
}

/** A newer version of the app, and how far putting it in is (src-tauri/src/updates.rs). */
export type Offer = { version: string } & (
  | { state: "ready" | "fetching" }
  | { state: "failed"; reason: string }
);

/** Named in src-tauri/src/lookout.rs. */
const NETWORKS_CHANGED = "networks-changed";
/** Named in src-tauri/src/updates.rs. */
const UPDATE_CHANGED = "update-changed";

/** What the app's own pages ask of its Rust side (src-tauri/src/commands.rs); a refusal comes as a `DesktopRefusal`. */
export const app = {
  networks: () => invoke<ListedNetwork[]>("networks"),
  /** Whether an OgCloud answers there. */
  checkAddress: (address: string) => invoke<void>("check_address", { address }),
  addNetwork: (address: string, name: string) =>
    invoke<Network>("add_network", { address, name }),
  renameNetwork: (id: string, name: string) =>
    invoke<void>("rename_network", { id, name }),
  removeNetwork: (id: string) => invoke<void>("remove_network", { id }),
  openNetwork: (id: string) => invoke<void>("open_network", { id }),
  /** For a network's window: goes on to its dashboard, which takes this page's place. */
  enterNetwork: (viewportHeight: number) =>
    invoke<void>("enter_network", { viewportHeight }),
  showNetworks: () => invoke<void>("show_networks"),
  wish: (id: string, wish: keyof Wishes, on: boolean) =>
    invoke<void>("wish", { id, wish, on }),
  settings: () => invoke<AllSettings>("settings"),
  changeSettings: (settings: Settings) =>
    invoke<void>("change_settings", { settings }),
  startWithComputer: (on: boolean) =>
    invoke<void>("start_with_computer", { on }),
  newerVersion: () => invoke<Offer | null>("newer_version"),
  update: () => invoke<void>("update"),
  /** Calls back whenever a network or how it stands has changed. Gives back what ends that. */
  onNetworksChanged: (changed: () => void) =>
    listen(NETWORKS_CHANGED, () => changed()),
  onUpdateChanged: (changed: () => void) =>
    listen(UPDATE_CHANGED, () => changed()),
};

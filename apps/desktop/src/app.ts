import { invoke } from "@tauri-apps/api/core";

/** A network this computer knows (src-tauri/src/networks.rs). */
export interface Network {
  id: string;
  name: string;
  origin: string;
}

/** What the app's own pages ask of its Rust side (src-tauri/src/commands.rs); a refusal comes as a `DesktopRefusal`. */
export const app = {
  networks: () => invoke<Network[]>("networks"),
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
};

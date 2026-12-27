use tauri_build::{AppManifest, Attributes};

/// Every command of the app. A page may call one only where a capability allows it by name.
const COMMANDS: &[&str] = &[
    // For the dashboard in a network's window, granted as that window opens (src/windows.rs).
    "access_token",
    "forget_access_token",
    "sign_in",
    "sign_out",
    "close_window",
    "show_networks",
    "zoom",
    // For the app's own pages (capabilities/).
    "networks",
    "check_address",
    "add_network",
    "rename_network",
    "remove_network",
    "open_network",
    "enter_network",
    "wish",
    "settings",
    "change_settings",
    "start_with_computer",
    "newer_version",
    "update",
];

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let manifest = AppManifest::new().commands(COMMANDS);
    Ok(tauri_build::try_build(
        Attributes::new().app_manifest(manifest),
    )?)
}

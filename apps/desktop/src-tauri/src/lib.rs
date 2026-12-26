//! OgCloud's desktop app: a window for each network's own dashboard (D-0314 to D-0317).

pub mod auth;
mod logging;
pub mod origin;
mod windows;

use tauri_plugin_log::log;

/// Runs the app until it quits.
pub fn run() -> tauri::Result<()> {
    tauri::Builder::default()
        // Starting the app a second time shows the one that runs.
        .plugin(tauri_plugin_single_instance::init(|app, _, _| {
            if let Err(error) = windows::show_networks(app) {
                log::error!("Could not show the networks window: {error}");
            }
        }))
        .plugin(logging::plugin())
        .setup(|app| Ok(windows::show_networks(app.handle())?))
        .run(tauri::generate_context!())
}

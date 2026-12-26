//! OgCloud's desktop app: a window for each network's own dashboard (D-0314 to D-0317).

pub mod auth;
mod commands;
mod downloads;
pub mod greeting;
mod http;
mod hub;
mod logging;
mod navigation;
pub mod networks;
pub mod origin;
mod profiles;
mod refusal;
mod texts;
mod windows;

use std::{error::Error, sync::Arc};

use tauri::{App, Manager};
use tauri_plugin_log::log;
use tauri_plugin_window_state::StateFlags;

use auth::SystemVault;
use hub::Hub;
use networks::Networks;
use texts::Texts;

/// Runs the app until it quits.
pub fn run() -> tauri::Result<()> {
    let placed = StateFlags::SIZE | StateFlags::POSITION | StateFlags::MAXIMIZED;
    tauri::Builder::default()
        // Starting the app a second time shows the one that runs.
        .plugin(tauri_plugin_single_instance::init(|app, _, _| {
            if let Err(error) = windows::show_networks(app) {
                log::error!("Could not show the networks window: {error}");
            }
        }))
        .plugin(logging::plugin())
        .plugin(tauri_plugin_opener::init())
        .plugin(
            tauri_plugin_window_state::Builder::new()
                .with_state_flags(placed)
                .build(),
        )
        .invoke_handler(tauri::generate_handler![
            commands::access_token,
            commands::forget_access_token,
            commands::sign_in,
            commands::sign_out,
            commands::close_window,
            commands::networks,
            commands::add_network,
            commands::rename_network,
            commands::remove_network,
            commands::open_network,
            commands::enter_network,
            commands::show_networks,
        ])
        .setup(set_up)
        .run(tauri::generate_context!())
}

fn set_up(app: &mut App) -> Result<(), Box<dyn Error>> {
    let networks = Networks::open(app.path().app_config_dir()?.join("networks.json"))?;
    let known = networks.all().to_vec();
    let vault = Arc::new(SystemVault::new(&app.config().identifier));
    app.manage(Hub::new(networks, vault, Texts::load()?.answer_pages()));

    let app = app.handle().clone();
    // Somebody with one network wants its dashboard, not a list of one.
    match &known[..] {
        [only] => windows::open_network(&app, only)?,
        _ => windows::show_networks(&app)?,
    }
    tauri::async_runtime::spawn(async move { profiles::tidy(&app, &known).await });
    Ok(())
}

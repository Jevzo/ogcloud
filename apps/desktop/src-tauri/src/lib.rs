//! OgCloud's desktop app: a window for each network's own dashboard (D-0314 to D-0317).

mod allowance;
pub mod api;
pub mod auth;
mod choice;
mod claims;
mod commands;
pub mod contract;
mod downloads;
pub mod events;
pub mod greeting;
mod held;
mod http;
mod hub;
mod logging;
mod lookout;
#[cfg(target_os = "macos")]
mod menu_bar;
mod navigation;
pub mod networks;
pub mod notices;
mod notifications;
pub mod origin;
mod profiles;
mod quit;
mod refusal;
mod settings;
mod stored;
mod texts;
mod tray;
mod updates;
pub mod watch;
mod windows;

use std::{error::Error, sync::Arc};

use tauri::{App, AppHandle, Manager, RunEvent, WindowEvent};
use tauri_plugin_log::log;
use tauri_plugin_window_state::StateFlags;

use auth::SystemVault;
use hub::Hub;
use networks::Networks;
use stored::Stored;
use texts::Texts;

/// Has the app start without a window, as it does with the computer.
const IN_BACKGROUND: &str = "--in-background";

/// Runs the app until it quits.
pub fn run() -> tauri::Result<()> {
    let placed = StateFlags::SIZE | StateFlags::POSITION | StateFlags::MAXIMIZED;
    tauri::Builder::default()
        // Starting the app a second time shows the one that runs.
        .plugin(tauri_plugin_single_instance::init(|app, _, _| {
            windows::later(app, |app| Ok(windows::show_start(app)?));
        }))
        .plugin(logging::plugin())
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_notification::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .plugin(
            tauri_plugin_autostart::Builder::new()
                .arg(IN_BACKGROUND)
                .build(),
        )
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
            commands::zoom,
            commands::check_address,
            commands::wish,
            commands::settings,
            commands::change_settings,
            commands::start_with_computer,
            commands::newer_version,
            commands::update,
        ])
        // The tray's menu and the menu bar alike.
        .on_menu_event(|app, event| choice::chosen(app, event.id().as_ref()))
        .setup(set_up)
        .build(tauri::generate_context!())?
        .run(go_on);
    Ok(())
}

fn set_up(app: &mut App) -> Result<(), Box<dyn Error>> {
    log::info!("OgCloud {} starts", app.package_info().version);
    let folder = app.path().app_config_dir()?;
    let networks = Networks::open(folder.join("networks.json"))?;
    let known = networks.all().to_vec();
    let settings = Stored::open(folder.join("settings.json"))?;
    let vault = Arc::new(SystemVault::new(&app.config().identifier));
    app.manage(Hub::new(networks, settings, vault, Texts::load()?));

    let app = app.handle().clone();
    #[cfg(target_os = "macos")]
    menu_bar::set_up(&app)?;
    notifications::set_up(&app)?;
    if let Err(error) = tray::set_up(&app) {
        log::warn!("There is no tray: {error}");
    }
    lookout::start_all(&app, &known);
    lookout::show_changes(&app);
    tauri::async_runtime::spawn(updates::look_out(app.clone()));
    // Whoever asked for an update wants to see that it went through, also where the old version had started unseen.
    let updated = updates::was_put_in(&app);
    if !updated && starts_unseen(&app) {
        log::info!("Started without a window");
        return Ok(());
    }
    windows::show_start(&app)?;
    // Only now: WebKit crashes when it is asked for its data before the first window is there.
    tauri::async_runtime::spawn(async move { profiles::tidy(&app).await });
    Ok(())
}

fn starts_unseen(app: &AppHandle) -> bool {
    std::env::args().any(|argument| argument == IN_BACKGROUND) && stays_unseen(app)
}

/// Whether the app goes on without a window, which it only does where somebody can reach it.
fn stays_unseen(app: &AppHandle) -> bool {
    app.state::<Hub>().settings().value().keep_running && tray::is_there(app)
}

/// Whether the app still has something to do once its last window has closed.
fn goes_on_without_windows(app: &AppHandle) -> bool {
    let hub = app.state::<Hub>();
    hub.ending().is_some() || hub.updates.is_being_put_in() || stays_unseen(app)
}

fn go_on(app: &AppHandle, event: RunEvent) {
    match event {
        // The last window has closed; whatever ends the app on purpose comes with a code.
        RunEvent::ExitRequested {
            code: None, api, ..
        } if goes_on_without_windows(app) => api.prevent_exit(),
        // Somebody goes on with the app who had asked it to end, and then stayed on a page with something to lose.
        RunEvent::WindowEvent {
            event: WindowEvent::CloseRequested { .. },
            ..
        } => app.state::<Hub>().set_ending(None),
        RunEvent::WindowEvent {
            event: WindowEvent::Destroyed,
            ..
        } => {
            if let Some(ending) = app.state::<Hub>().ending() {
                quit::end(app, ending);
            }
        }
        // Somebody clicked the app in the Dock.
        #[cfg(target_os = "macos")]
        RunEvent::Reopen {
            has_visible_windows: false,
            ..
        } => windows::later(app, |app| Ok(windows::show_start(app)?)),
        _ => {}
    }
}

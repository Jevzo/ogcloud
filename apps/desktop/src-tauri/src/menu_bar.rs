//! The menu bar of macOS. Tauri's own ends the app at once, whatever its pages have to lose.

use tauri::{
    AppHandle, Manager,
    menu::{Menu, PredefinedMenuItem as System, Submenu, WINDOW_SUBMENU_ID},
};

use crate::{choice::Choice, hub::Hub};

pub fn set_up(app: &AppHandle) -> tauri::Result<()> {
    let hub = app.state::<Hub>();
    let (own, shared) = (hub.texts.menu(), hub.texts.tray());
    let line = || System::separator(app);
    let app_menu = Submenu::with_items(
        app,
        &app.package_info().name,
        true,
        &[
            &System::about(app, None, None)?,
            &line()?,
            &Choice::Settings.item(app, &own.settings, Some("Cmd+,"))?,
            &line()?,
            &System::services(app, None)?,
            &line()?,
            &System::hide(app, None)?,
            &System::hide_others(app, None)?,
            &System::show_all(app, None)?,
            &line()?,
            &Choice::Quit.item(app, &shared.quit, Some("Cmd+Q"))?,
        ],
    )?;
    let file = Submenu::with_items(
        app,
        &own.file,
        true,
        &[
            &Choice::Networks.item(app, &shared.networks, None)?,
            &System::close_window(app, None)?,
        ],
    )?;
    // Without these, the system's keys for them do nothing in a page.
    let edit = Submenu::with_items(
        app,
        &own.edit,
        true,
        &[
            &System::undo(app, None)?,
            &System::redo(app, None)?,
            &line()?,
            &System::cut(app, None)?,
            &System::copy(app, None)?,
            &System::paste(app, None)?,
            &System::select_all(app, None)?,
        ],
    )?;
    let view = Submenu::with_items(app, &own.view, true, &[&System::fullscreen(app, None)?])?;
    let window = Submenu::with_id_and_items(
        app,
        WINDOW_SUBMENU_ID,
        &own.window,
        true,
        &[&System::minimize(app, None)?, &System::maximize(app, None)?],
    )?;
    app.set_menu(Menu::with_items(
        app,
        &[&app_menu, &file, &edit, &view, &window],
    )?)?;
    Ok(())
}

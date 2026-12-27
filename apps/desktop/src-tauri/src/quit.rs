use tauri::{AppHandle, Manager};

use crate::{hub::Hub, updates, windows};

/// Why the app ends.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Ending {
    Quit,
    /// Another version takes this one's place.
    Update,
}

/// Ends the app once no page has anything to lose. A page that has asks somebody itself; once they leave it, its window
/// closes, and this goes on (`go_on` in lib.rs).
pub fn end(app: &AppHandle, ending: Ending) {
    if app.state::<Hub>().updates.is_being_put_in() {
        // Cut off now, it could leave nothing that starts.
        return;
    }
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        app.state::<Hub>().set_ending(Some(ending));
        for window in windows::of_networks(&app) {
            if !windows::may_close(&window).await {
                return;
            }
        }
        match ending {
            Ending::Quit => app.exit(0),
            Ending::Update => windows::later(&app, |app| Ok(updates::install(app)?)),
        }
    });
}

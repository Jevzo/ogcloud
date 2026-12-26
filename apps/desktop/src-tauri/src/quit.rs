use tauri::{AppHandle, Manager};

use crate::{hub::Hub, windows};

/// Quits once no page has anything to lose. A page that has asks somebody itself; once they leave it, its window closes,
/// and quitting goes on (`go_on` in lib.rs).
pub fn quit(app: &AppHandle) {
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        app.state::<Hub>().set_quitting(true);
        for window in windows::of_networks(&app) {
            if !windows::may_close(&window).await {
                return;
            }
        }
        app.exit(0);
    });
}

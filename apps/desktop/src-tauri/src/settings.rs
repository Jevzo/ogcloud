use serde::{Deserialize, Serialize};

/// What somebody chose for the app on this computer; whether it starts with the computer is the system's to know.
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Settings {
    /// Whether the app goes on watching from the tray once its last window is closed.
    pub keep_running: bool,
}

/// GNOME shows no tray without an extension, and an app nobody sees should not run unasked.
const KEEPS_RUNNING_UNASKED: bool = cfg!(not(target_os = "linux"));

impl Default for Settings {
    fn default() -> Self {
        Self {
            keep_running: KEEPS_RUNNING_UNASKED,
        }
    }
}

use tauri::{Runtime, plugin::TauriPlugin};
use tauri_plugin_log::{RotationStrategy, Target, TargetKind, log::LevelFilter};

const LARGEST_FILE_BYTES: u128 = 1_000_000;

/// Logs to the terminal and to one file that starts over when it is full, so logs never pile up.
pub fn plugin<R: Runtime>() -> TauriPlugin<R> {
    tauri_plugin_log::Builder::new()
        .level(LevelFilter::Info)
        .targets([
            Target::new(TargetKind::Stdout),
            Target::new(TargetKind::LogDir { file_name: None }),
        ])
        .max_file_size(LARGEST_FILE_BYTES)
        .rotation_strategy(RotationStrategy::KeepOne)
        .build()
}

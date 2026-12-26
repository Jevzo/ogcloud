//! What the web view keeps for a network's pages (storage, cookies, cache), apart from every other network's.

use tauri::{AppHandle, Manager, Runtime, WebviewWindowBuilder};
use tauri_plugin_log::log;
use uuid::Uuid;

use crate::networks::Network;

/// Gives a network's window a store of its own.
pub fn isolate<'a, R: Runtime, M: Manager<R>>(
    builder: WebviewWindowBuilder<'a, R, M>,
    _app: &AppHandle<R>,
    network: Uuid,
) -> tauri::Result<WebviewWindowBuilder<'a, R, M>> {
    #[cfg(not(target_os = "linux"))]
    return Ok(builder.profile_identifier(network.into_bytes()));
    #[cfg(target_os = "linux")]
    return Ok(builder.data_directory(folders(_app)?.join(network.to_string())));
}

/// Deletes the stores of networks that are gone. One still in use goes at the next start.
pub async fn tidy<R: Runtime>(app: &AppHandle<R>, known: &[Network]) {
    let stored = match stored(app).await {
        Ok(stored) => stored,
        Err(error) => return log::warn!("Could not look for left-over data: {error}"),
    };
    for id in stored {
        if known.iter().any(|network| network.id == id) {
            continue;
        }
        match remove(app, id).await {
            Ok(()) => log::info!("Deleted what the pages of the removed network {id} had stored"),
            Err(error) => log::warn!("The data of the removed network {id} stays: {error}"),
        }
    }
}

#[cfg(not(target_os = "linux"))]
async fn stored<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<Vec<Uuid>> {
    let stored = app.fetch_profile_identifiers().await?;
    Ok(stored.into_iter().map(Uuid::from_bytes).collect())
}

#[cfg(not(target_os = "linux"))]
async fn remove<R: Runtime>(app: &AppHandle<R>, network: Uuid) -> tauri::Result<()> {
    app.remove_profile(network.into_bytes()).await
}

#[cfg(target_os = "linux")]
fn folders<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<std::path::PathBuf> {
    Ok(app.path().app_local_data_dir()?.join("networks"))
}

#[cfg(target_os = "linux")]
async fn stored<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<Vec<Uuid>> {
    let folders = match std::fs::read_dir(folders(app)?) {
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(Vec::new()),
        folders => folders?,
    };
    let names = folders.flatten().map(|folder| folder.file_name());
    Ok(names
        .filter_map(|name| Uuid::parse_str(name.to_str()?).ok())
        .collect())
}

#[cfg(target_os = "linux")]
async fn remove<R: Runtime>(app: &AppHandle<R>, network: Uuid) -> tauri::Result<()> {
    Ok(std::fs::remove_dir_all(
        folders(app)?.join(network.to_string()),
    )?)
}

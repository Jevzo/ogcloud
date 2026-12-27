//! What the web view keeps for a network's pages (storage, cookies, cache), apart from every other network's.

use std::time::Duration;

use tauri::{AppHandle, Manager, Runtime, WebviewWindowBuilder};
use tauri_plugin_log::log;
use tokio::time::sleep;
use uuid::Uuid;

use crate::hub::Hub;

const TRIES: usize = 5;
const PAUSE: Duration = Duration::from_secs(2);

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

/// Deletes the stores of networks that are gone, which works only a moment after their windows closed. One that stays in
/// use goes at the next start.
pub async fn tidy(app: &AppHandle) {
    if app.state::<Hub>().networks().may_lack_some() {
        log::warn!(
            "Nothing that networks' pages stored is deleted, since the list may lack some of them"
        );
        return;
    }
    for _ in 0..TRIES {
        match delete_left_over(app).await {
            Ok(()) => return,
            Err(error) => {
                log::info!("What a removed network's pages stored stays for now: {error}")
            }
        }
        sleep(PAUSE).await;
    }
}

async fn delete_left_over(app: &AppHandle) -> tauri::Result<()> {
    // In this order, so a network added meanwhile is known.
    let stored = stored(app).await?;
    let known = app.state::<Hub>().networks().all().to_vec();
    for id in stored {
        if known.iter().any(|network| network.id == id) {
            continue;
        }
        remove(app, id).await?;
        log::info!("Deleted what the pages of the removed network {id} had stored");
    }
    Ok(())
}

#[cfg(not(target_os = "linux"))]
async fn stored(app: &AppHandle) -> tauri::Result<Vec<Uuid>> {
    let stored = app.fetch_profile_identifiers().await?;
    Ok(stored.into_iter().map(Uuid::from_bytes).collect())
}

#[cfg(not(target_os = "linux"))]
async fn remove(app: &AppHandle, network: Uuid) -> tauri::Result<()> {
    app.remove_profile(network.into_bytes()).await
}

#[cfg(target_os = "linux")]
fn folders<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<std::path::PathBuf> {
    Ok(app.path().app_local_data_dir()?.join("networks"))
}

#[cfg(target_os = "linux")]
async fn stored(app: &AppHandle) -> tauri::Result<Vec<Uuid>> {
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
async fn remove(app: &AppHandle, network: Uuid) -> tauri::Result<()> {
    Ok(std::fs::remove_dir_all(
        folders(app)?.join(network.to_string()),
    )?)
}

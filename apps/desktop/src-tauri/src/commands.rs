//! What pages may ask of the app; build.rs and the capabilities say which page may ask what.

use tauri::{AppHandle, State, WebviewWindow};
use tauri_plugin_log::log;
use tauri_plugin_opener::OpenerExt;
use uuid::Uuid;

use crate::{
    greeting,
    hub::Hub,
    networks::{Network, NetworksError},
    origin::Origin,
    profiles,
    refusal::Refusal,
    windows,
};

type Answer<T> = Result<T, Refusal>;

/// The network whose window asks; a page cannot name another one.
fn asking(window: &WebviewWindow) -> Result<Uuid, NetworksError> {
    windows::network_of(window.label()).ok_or(NetworksError::Gone)
}

#[tauri::command]
pub async fn access_token(window: WebviewWindow, hub: State<'_, Hub>) -> Answer<String> {
    Ok(hub.session(asking(&window)?)?.access_token().await?)
}

#[tauri::command]
pub async fn forget_access_token(
    window: WebviewWindow,
    hub: State<'_, Hub>,
    refused: Option<String>,
) -> Answer<()> {
    let session = hub.session(asking(&window)?)?;
    session.forget_access_token(refused.as_deref()).await;
    Ok(())
}

#[tauri::command]
pub async fn sign_in(window: WebviewWindow, hub: State<'_, Hub>) -> Answer<()> {
    let session = hub.session(asking(&window)?)?;
    let open = |page: &url::Url| window.opener().open_url(page.as_str(), None::<&str>);
    session.sign_in(open, &hub.answers).await?;
    Ok(windows::show(&window)?)
}

#[tauri::command]
pub async fn sign_out(window: WebviewWindow, hub: State<'_, Hub>) -> Answer<()> {
    Ok(hub.session(asking(&window)?)?.sign_out().await?)
}

/// For a page that was asked first, since something in it would be lost.
#[tauri::command]
pub fn close_window(window: WebviewWindow) -> Answer<()> {
    Ok(window.destroy()?)
}

#[tauri::command]
pub fn networks(hub: State<'_, Hub>) -> Vec<Network> {
    hub.networks().all().to_vec()
}

#[tauri::command]
pub async fn add_network(hub: State<'_, Hub>, address: String, name: String) -> Answer<Network> {
    let origin = Origin::parse(&address)?;
    greeting::is_ogcloud(&origin).await?;
    let name = match name.trim() {
        "" => origin.host().to_owned(),
        name => name.to_owned(),
    };
    let id = Uuid::now_v7();
    Ok(hub.networks().add(Network { id, name, origin })?)
}

#[tauri::command]
pub fn rename_network(app: AppHandle, hub: State<'_, Hub>, id: Uuid, name: String) -> Answer<()> {
    hub.networks().rename(id, &name)?;
    Ok(windows::retitle(&app, &hub.network(id)?)?)
}

/// Signs out and forgets everything about the network; one that does not answer is forgotten all the same.
#[tauri::command]
pub async fn remove_network(app: AppHandle, hub: State<'_, Hub>, id: Uuid) -> Answer<()> {
    let session = hub.session(id)?;
    if let Err(error) = session.sign_out().await {
        log::warn!("A removed network keeps its login until that runs out: {error}");
        session.discard().await;
    }
    windows::destroy(&app, id)?;
    hub.remove(id)?;
    let known = hub.networks().all().to_vec();
    profiles::tidy(&app, &known).await;
    Ok(())
}

#[tauri::command]
pub async fn open_network(app: AppHandle, hub: State<'_, Hub>, id: Uuid) -> Answer<()> {
    Ok(windows::open_network(&app, &hub.network(id)?)?)
}

#[tauri::command]
pub async fn show_networks(app: AppHandle) -> Answer<()> {
    Ok(windows::show_networks(&app)?)
}

/// Takes a network's window from the app's own page to the dashboard, once that is known to answer.
#[tauri::command]
pub async fn enter_network(
    window: WebviewWindow,
    hub: State<'_, Hub>,
    viewport_height: f64,
) -> Answer<()> {
    let network = hub.network(asking(&window)?)?;
    windows::fit(&window, viewport_height)?;
    greeting::has_dashboard(&network.origin).await?;
    Ok(window.navigate(network.origin.at("/"))?)
}

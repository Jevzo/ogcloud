//! What pages may ask of the app; build.rs and the capabilities say which page may ask what.

use serde::Serialize;
use tauri::{AppHandle, State, WebviewWindow};
use tauri_plugin_autostart::ManagerExt;
use tauri_plugin_log::log;
use tauri_plugin_opener::OpenerExt;
use uuid::Uuid;

use crate::{
    greeting,
    hub::Hub,
    lookout,
    networks::{Network, NetworksError},
    notices::Wishes,
    origin::Origin,
    profiles,
    refusal::Refusal,
    settings::Settings,
    texts::Glance,
    updates::{self, Offer},
    windows::{self, OwnPage},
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

/// A network in the app's own pages.
#[derive(Serialize)]
pub struct Listed {
    #[serde(flatten)]
    network: Network,
    standing: Glance,
}

#[tauri::command]
pub fn networks(hub: State<'_, Hub>) -> Vec<Listed> {
    let listed = |(network, standing)| Listed {
        network,
        standing: hub.texts.glance(&standing),
    };
    hub.standings().into_iter().map(listed).collect()
}

#[tauri::command]
pub async fn add_network(
    app: AppHandle,
    hub: State<'_, Hub>,
    address: String,
    name: String,
) -> Answer<Network> {
    let origin = Origin::parse(&address)?;
    greeting::is_ogcloud(&origin).await?;
    let name = match name.trim() {
        "" => origin.host().to_owned(),
        name => name.to_owned(),
    };
    let network = hub.networks().add(Network {
        id: Uuid::now_v7(),
        name,
        origin,
        wishes: Wishes::default(),
    })?;
    lookout::start(&app, &network)?;
    lookout::show_changes(&app);
    Ok(network)
}

#[tauri::command]
pub fn rename_network(app: AppHandle, hub: State<'_, Hub>, id: Uuid, name: String) -> Answer<()> {
    hub.networks().rename(id, &name)?;
    lookout::show_changes(&app);
    Ok(windows::retitle(&app, &hub.network(id)?)?)
}

/// What somebody wants to be told about a network.
#[tauri::command]
pub fn wish(app: AppHandle, hub: State<'_, Hub>, id: Uuid, wishes: Wishes) -> Answer<()> {
    hub.networks().wish(id, wishes)?;
    lookout::show_changes(&app);
    Ok(())
}

/// Signs out and forgets everything about the network; one that does not answer is forgotten all the same.
#[tauri::command]
pub async fn remove_network(app: AppHandle, hub: State<'_, Hub>, id: Uuid) -> Answer<()> {
    let session = hub.session(id)?;
    // First, or it would tell that somebody is signed out.
    hub.lookout.forget(id);
    if let Err(error) = session.sign_out().await {
        log::warn!("A removed network keeps its login until that runs out: {error}");
        session.discard().await;
    }
    windows::destroy(&app, id)?;
    hub.remove(id)?;
    lookout::show_changes(&app);
    tauri::async_runtime::spawn(async move { profiles::tidy(&app).await });
    Ok(())
}

#[tauri::command]
pub async fn open_network(app: AppHandle, hub: State<'_, Hub>, id: Uuid) -> Answer<()> {
    Ok(windows::open_network(&app, &hub.network(id)?, None)?)
}

#[tauri::command]
pub async fn show_networks(app: AppHandle) -> Answer<()> {
    Ok(windows::show_own(&app, OwnPage::Networks)?)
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
    let page = hub.take_destination(network.id);
    let page = page.as_deref().unwrap_or("/");
    Ok(window.navigate(network.origin.at(page))?)
}

/// What the settings page shows.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AllSettings {
    #[serde(flatten)]
    settings: Settings,
    starts_with_computer: bool,
    /// The app's own.
    version: String,
}

#[tauri::command]
pub fn settings(app: AppHandle, hub: State<'_, Hub>) -> Answer<AllSettings> {
    Ok(AllSettings {
        settings: *hub.settings().value(),
        starts_with_computer: app.autolaunch().is_enabled()?,
        version: app.package_info().version.to_string(),
    })
}

#[tauri::command]
pub fn change_settings(hub: State<'_, Hub>, settings: Settings) -> Answer<()> {
    Ok(hub.settings().save(settings)?)
}

#[tauri::command]
pub fn start_with_computer(app: AppHandle, on: bool) -> Answer<()> {
    let autolaunch = app.autolaunch();
    Ok(if on {
        autolaunch.enable()
    } else {
        autolaunch.disable()
    }?)
}

#[tauri::command]
pub fn newer_version(hub: State<'_, Hub>) -> Option<Offer> {
    hub.updates.offer()
}

/// Puts the newer version in; how that goes shows in `newer_version`.
#[tauri::command]
pub async fn update(app: AppHandle) {
    updates::update(&app).await;
}

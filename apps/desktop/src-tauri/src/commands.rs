//! What pages may ask of the app; build.rs and the capabilities say which page may ask what.

use serde::Serialize;
use tauri::{AppHandle, Manager, State, WebviewWindow};
use tauri_plugin_autostart::ManagerExt;
use tauri_plugin_log::log;
use url::Url;
use uuid::Uuid;

use crate::{
    greeting,
    hub::Hub,
    lookout,
    networks::{Network, NetworksError},
    notices::{Wish, Wishes},
    origin::Origin,
    profiles,
    refusal::Refusal,
    settings::Settings,
    texts::Glance,
    updates::{self, Offer},
    windows::{self, OwnPage},
};

type Answer<T> = Result<T, Refusal>;

const SMALLEST_ZOOM: f64 = 0.2;
const LARGEST_ZOOM: f64 = 5.0;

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
    let id = asking(&window)?;
    let session = hub.session(id)?;
    let open = |page: &Url| windows::open_outside(window.app_handle(), id, page);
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

/// Zooms the window that asks and gives back how far, as there is an end to it.
#[tauri::command]
pub fn zoom(window: WebviewWindow, level: f64) -> Answer<f64> {
    let level = level.clamp(SMALLEST_ZOOM, LARGEST_ZOOM);
    window.set_zoom(level)?;
    Ok(level)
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

/// Whether an OgCloud answers at an address. It takes a while, in which somebody may think better of adding it.
#[tauri::command]
pub async fn check_address(address: String) -> Answer<()> {
    Ok(greeting::is_ogcloud(&Origin::parse(&address)?).await?)
}

#[tauri::command]
pub fn add_network(
    app: AppHandle,
    hub: State<'_, Hub>,
    address: String,
    name: String,
) -> Answer<Network> {
    let origin = Origin::parse(&address)?;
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
pub fn wish(app: AppHandle, hub: State<'_, Hub>, id: Uuid, wish: Wish, on: bool) -> Answer<()> {
    hub.networks().wish(id, wish, on)?;
    lookout::show_changes(&app);
    Ok(())
}

/// Signs out and forgets everything about the network; one that does not answer is forgotten all the same.
#[tauri::command]
pub async fn remove_network(app: AppHandle, hub: State<'_, Hub>, id: Uuid) -> Answer<()> {
    let session = hub.session(id)?;
    // First, so that a list that cannot be saved leaves everything as it is.
    hub.remove(id)?;
    lookout::show_changes(&app);
    windows::destroy(&app, id)?;
    if let Err(error) = session.sign_out().await {
        log::warn!("A removed network keeps its login until that runs out: {error}");
        session.discard().await;
    }
    tauri::async_runtime::spawn(async move { profiles::tidy(&app).await });
    Ok(())
}

#[tauri::command]
pub async fn open_network(app: AppHandle, hub: State<'_, Hub>, id: Uuid) -> Answer<()> {
    Ok(windows::open_network(&app, &hub.network(id)?, None)?)
}

/// Shows the list to whoever looks at the page that asks; any other one could push it to the front for ever.
#[tauri::command]
pub async fn show_networks(window: WebviewWindow, hub: State<'_, Hub>) -> Answer<()> {
    if hub.is_in_front(asking(&window)?) {
        windows::show_own(window.app_handle(), OwnPage::Networks)?;
    }
    Ok(())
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

use std::{collections::HashMap, path::PathBuf, sync::Mutex, time::Duration};

use serde::Deserialize;
use tauri::{
    AppHandle, LogicalSize, Manager, Webview, WebviewUrl, WebviewWindow, WebviewWindowBuilder,
    WindowEvent,
    ipc::CapabilityBuilder,
    webview::{
        DownloadEvent, NewWindowResponse, PageLoadEvent, PermissionKind, PermissionResponse,
    },
};
use tauri_plugin_log::log;
use tauri_plugin_opener::OpenerExt;
use tokio::{
    sync::mpsc,
    time::{Instant, timeout},
};
use url::{Position, Url, form_urlencoded};
use uuid::Uuid;

use crate::{
    downloads::free_place,
    held::Deed,
    hub::{Hub, lock},
    navigation::{Way, way, way_out},
    networks::Network,
    notifications, profiles,
    refusal::Refusal,
};

/// The window of the app's own pages.
pub const NETWORKS: &str = "networks";
const NETWORKS_SIZE: (f64, f64) = (720.0, 560.0);
const NETWORKS_SMALLEST: (f64, f64) = (560.0, 420.0);

const NETWORK_PREFIX: &str = "network-";
/// What the dashboard may ask of the app. Tauri's own way to zoom would let it zoom every window (zoom.js).
const FOR_DASHBOARDS: [&str; 7] = [
    "allow-access-token",
    "allow-forget-access-token",
    "allow-sign-in",
    "allow-sign-out",
    "allow-close-window",
    "allow-show-networks",
    "allow-zoom",
];

/// The share of the screen a network's window takes when it opens for the first time.
const FIRST_SHARE: f64 = 0.8;

/// The app's own pages, where the system has them: Windows knows no schemes of its own.
const OWN_PAGES: &str = if cfg!(windows) {
    "http://tauri.localhost/"
} else {
    "tauri://localhost/"
};

/// Answers whether the page has nothing to lose (bridge.js).
const MAY_CLOSE: &str = "window.ogcloudMayClose()";
/// A page that hangs answers nothing, and must not keep its window open.
const CLOSE_PATIENCE: Duration = Duration::from_secs(2);

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Layout {
    smallest_window: Size,
}

#[derive(Clone, Copy, Debug, Deserialize, PartialEq)]
struct Size {
    width: f64,
    height: f64,
}

impl From<LogicalSize<f64>> for Size {
    fn from(size: LogicalSize<f64>) -> Self {
        Self {
            width: size.width,
            height: size.height,
        }
    }
}

/// The smallest layout the dashboard is made for (D-0170).
fn smallest_layout() -> serde_json::Result<Size> {
    let layout = include_str!("../../../../packages/tokens/src/generated/layout.json");
    serde_json::from_str::<Layout>(layout).map(|layout| layout.smallest_window)
}

fn label(network: Uuid) -> String {
    format!("{NETWORK_PREFIX}{network}")
}

/// Which network a window belongs to.
pub fn network_of(label: &str) -> Option<Uuid> {
    Uuid::parse_str(label.strip_prefix(NETWORK_PREFIX)?).ok()
}

/// Brings a window to the front.
pub fn show(window: &WebviewWindow) -> tauri::Result<()> {
    window.unminimize()?;
    window.show()?;
    window.set_focus()
}

/// Goes on beside the main thread, where Windows cannot make a window while it handles an event.
pub fn later(
    app: &AppHandle,
    go_on: impl FnOnce(&AppHandle) -> Result<(), Refusal> + Send + 'static,
) {
    let app = app.clone();
    tauri::async_runtime::spawn_blocking(move || {
        if let Err(refusal) = go_on(&app) {
            log::error!("Something did not go through: {refusal:?}");
        }
    });
}

/// Shows what somebody expects who opens the app: the dashboard of their only network, or the list.
pub fn show_start(app: &AppHandle) -> tauri::Result<()> {
    let networks = app.state::<Hub>().networks().all().to_vec();
    match &networks[..] {
        [only] => open_network(app, only, None),
        _ => show_own(app, OwnPage::Networks),
    }
}

/// The app's own pages (src/own-pages.tsx).
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum OwnPage {
    Networks,
    Settings,
}

impl OwnPage {
    /// What stands behind the `#` of its address.
    fn name(self) -> &'static str {
        match self {
            Self::Networks => "networks",
            Self::Settings => "settings",
        }
    }
}

/// Shows one of the app's own pages, all of which share a window.
pub fn show_own(app: &AppHandle, page: OwnPage) -> tauri::Result<()> {
    let name = page.name();
    let hub = app.state::<Hub>();
    let claim = hub.claims.take(NETWORKS);
    if let Some(window) = app.get_webview_window(NETWORKS) {
        window.eval(format!("location.hash = '{name}'"))?;
        return show(&window);
    }
    if claim.is_none() {
        return Ok(());
    }
    let opener = app.clone();
    let address = WebviewUrl::App(format!("index.html#{name}").into());
    WebviewWindowBuilder::new(app, NETWORKS, address)
        .title("OgCloud")
        .inner_size(NETWORKS_SIZE.0, NETWORKS_SIZE.1)
        .min_inner_size(NETWORKS_SMALLEST.0, NETWORKS_SMALLEST.1)
        .on_navigation(move |url| is_own_page(&opener, url))
        .on_page_load(|window, load| {
            if load.event() == PageLoadEvent::Finished {
                log::info!("The {} window shows {}", window.label(), load.url());
            }
        })
        .build()?;
    Ok(())
}

/// Shows a network's window, which starts on a page of the app's own, and [page] of its dashboard if there is one to show.
pub fn open_network(app: &AppHandle, network: &Network, page: Option<&str>) -> tauri::Result<()> {
    let label = label(network.id);
    let hub = app.state::<Hub>();
    let claim = hub.claims.take(&label);
    if let Some(window) = app.get_webview_window(&label) {
        if let Some(page) = page {
            visit(&window, network, page)?;
        }
        return show(&window);
    }
    if let Some(page) = page {
        hub.send_to(network.id, page);
    }
    if claim.is_none() {
        return Ok(());
    }
    app.add_capability(
        FOR_DASHBOARDS.iter().fold(
            CapabilityBuilder::new(&label)
                .window(&label)
                .local(false)
                .remote(format!("{}/*", network.origin)),
            |capability, permission| capability.permission(*permission),
        ),
    )?;

    let size = first_size(app)?;
    let builder = WebviewWindowBuilder::new(app, &label, entering(network))
        .title(&network.name)
        .inner_size(size.width, size.height)
        .prevent_overflow()
        .zoom_hotkeys_enabled(cfg!(windows))
        .initialization_script(include_str!("bridge.js"))
        .initialization_script(if cfg!(windows) {
            ""
        } else {
            include_str!("zoom.js")
        })
        .on_navigation(navigation(app, network))
        .on_new_window({
            let (app, id) = (app.clone(), network.id);
            move |url, _| {
                if way_out(&url) == Way::Outside {
                    lead_outside(&app, id, &url);
                }
                NewWindowResponse::Deny
            }
        })
        .on_download(downloads(network.id))
        // The dashboard has no use for any of them, and macOS would grant the first two unasked.
        .on_permission_request(|_, kind| match kind {
            PermissionKind::Camera
            | PermissionKind::Microphone
            | PermissionKind::Geolocation
            | PermissionKind::Notifications => PermissionResponse::Deny,
            _ => PermissionResponse::Default,
        });
    let window = profiles::isolate(builder, app, network.id)?.build()?;
    window.on_window_event({
        let (window, network) = (window.clone(), network.id);
        move |event| match event {
            WindowEvent::CloseRequested { api, .. } => {
                api.prevent_close();
                close(&window);
            }
            // Asked for it, Windows says that a window whose page has the keyboard is not in front.
            WindowEvent::Focused(focused) => window.state::<Hub>().focus(network, *focused),
            WindowEvent::Destroyed => {
                let hub = window.state::<Hub>();
                hub.focus(network, false);
                // A page it never got to is not where the next window should start.
                hub.take_destination(network);
            }
            _ => {}
        }
    });
    Ok(())
}

/// Has an open window go to a page of its dashboard, now or as soon as that answers.
fn visit(window: &WebviewWindow, network: &Network, page: &str) -> tauri::Result<()> {
    if network.origin.holds(&window.url()?) {
        let page = serde_json::to_string(page)?;
        return window.eval(format!("window.ogcloudVisit({page})"));
    }
    window.state::<Hub>().send_to(network.id, page);
    Ok(())
}

/// Whether somebody looks at a network's window right now.
pub fn of_networks(app: &AppHandle) -> Vec<WebviewWindow> {
    let windows = app.webview_windows();
    let of_network = |(label, window)| network_of(label).map(|_| window);
    windows
        .iter()
        .filter_map(|(label, window)| of_network((label.as_str(), window.clone())))
        .collect()
}

/// The app's own page that a network's window shows until the dashboard answers.
fn entering(network: &Network) -> WebviewUrl {
    let name = form_urlencoded::Serializer::new(String::new())
        .append_pair("entering", &network.name)
        .finish();
    WebviewUrl::App(format!("index.html?{name}").into())
}

pub fn retitle(app: &AppHandle, network: &Network) -> tauri::Result<()> {
    match app.get_webview_window(&label(network.id)) {
        Some(window) => window.set_title(&network.name),
        None => Ok(()),
    }
}

/// Closes a network's window without asking its page.
pub fn destroy(app: &AppHandle, network: Uuid) -> tauri::Result<()> {
    app.state::<Hub>().end.call_off();
    match app.get_webview_window(&label(network)) {
        Some(window) => window.destroy(),
        None => Ok(()),
    }
}

/// Keeps a network's window from getting smaller than the smallest layout, whatever the system's title bar takes of it.
pub fn fit(window: &WebviewWindow, page_height: f64) -> tauri::Result<()> {
    let Some(monitor) = window.current_monitor()? else {
        return Ok(());
    };
    let scale = window.scale_factor()?;
    let inner = Size::from(window.inner_size()?.to_logical(scale));
    let outer = Size::from(window.outer_size()?.to_logical(scale));
    let room = Size::from(monitor.work_area().size.to_logical(monitor.scale_factor()));
    let smallest = smallest_inner(smallest_layout()?, page_height, inner, outer, room);
    window.set_min_size(Some(LogicalSize::new(smallest.width, smallest.height)))?;
    if inner.width < smallest.width || inner.height < smallest.height {
        window.set_size(LogicalSize::new(
            inner.width.max(smallest.width),
            inner.height.max(smallest.height),
        ))?;
    }
    Ok(())
}

/// The window's own size for the smallest layout, but never more than the screen has room for.
fn smallest_inner(layout: Size, page_height: f64, inner: Size, outer: Size, room: Size) -> Size {
    // macOS counts the title bar into the window's inside.
    let bar = (inner.height - page_height).max(0.0);
    Size {
        width: layout
            .width
            .min(room.width - (outer.width - inner.width).max(0.0)),
        height: (layout.height + bar).min(room.height - (outer.height - inner.height).max(0.0)),
    }
}

fn first_size(app: &AppHandle) -> tauri::Result<Size> {
    let smallest = smallest_layout()?;
    let Some(monitor) = app.primary_monitor()? else {
        return Ok(smallest);
    };
    let room = Size::from(monitor.work_area().size.to_logical(monitor.scale_factor()));
    Ok(Size {
        width: smallest.width.max(room.width * FIRST_SHARE),
        height: smallest.height.max(room.height * FIRST_SHARE),
    })
}

fn navigation(app: &AppHandle, network: &Network) -> impl Fn(&Url) -> bool + Send + 'static {
    let (app, id, network) = (app.clone(), network.id, network.origin.clone());
    move |url| {
        if is_own_page(&app, url) {
            return true;
        }
        match way(&network, url) {
            Way::Here => true,
            Way::Outside => {
                lead_outside(&app, id, url);
                false
            }
            Way::Nowhere => {
                log::warn!("A page of {network} may not lead to {}", without_query(url));
                false
            }
        }
    }
}

fn is_own_page(app: &AppHandle, url: &Url) -> bool {
    if tauri::is_dev() {
        let pages = app.config().build.dev_url.as_ref();
        return pages.is_some_and(|pages| pages.origin() == url.origin());
    }
    url.as_str().starts_with(OWN_PAGES)
}

#[derive(Debug, thiserror::Error)]
pub enum OutsideError {
    #[error("its pages open too much at once")]
    TooMuch,
    #[error(transparent)]
    Opener(#[from] tauri_plugin_opener::Error),
}

/// Opens an address a network's page names in another program, such as the system's browser.
pub fn open_outside(app: &AppHandle, network: Uuid, url: &Url) -> Result<(), OutsideError> {
    let allowances = &app.state::<Hub>().allowances;
    if !allowances.outside.take(network, Instant::now()) {
        return Err(OutsideError::TooMuch);
    }
    Ok(app.opener().open_url(url.as_str(), None::<&str>)?)
}

fn lead_outside(app: &AppHandle, network: Uuid, url: &Url) {
    if let Err(error) = open_outside(app, network, url) {
        log::error!("Could not open {} outside: {error}", without_query(url));
    }
}

/// An address as the log may hold it: a query can carry a download's ticket.
fn without_query(url: &Url) -> &str {
    &url[..Position::AfterPath]
}

/// Puts a network's downloads into the system's folder for them, and tells when one has arrived, as no window shows that.
fn downloads(network: Uuid) -> impl Fn(Webview, DownloadEvent<'_>) -> bool + Send + Sync + 'static {
    // macOS does not say where a download went once it ends.
    let under_way = Mutex::new(HashMap::<Url, PathBuf>::new());
    move |webview, event| {
        let app = webview.app_handle();
        match event {
            DownloadEvent::Requested { url, destination } => {
                let allowances = &app.state::<Hub>().allowances;
                if !allowances.downloads.take(network, Instant::now()) {
                    log::warn!("A network's pages download too much at once");
                    return false;
                }
                let folder = app.path().download_dir();
                let name = destination.file_name().and_then(|name| name.to_str());
                match (folder, name) {
                    (Ok(folder), Some(name)) => {
                        *destination = free_place(&folder, name, |place| place.exists());
                    }
                    _ => log::warn!("A download goes where the system says"),
                }
                lock(&under_way).insert(url, destination.clone());
            }
            DownloadEvent::Finished { url, success, .. } => {
                log::info!(
                    "The download of {} ended, complete: {success}",
                    without_query(&url)
                );
                if let Some(file) = lock(&under_way).remove(&url) {
                    notifications::tell_download(app, network, file, success);
                }
            }
            _ => {}
        }
        true
    }
}

/// Closes a network's window, unless its page has something to lose.
fn close(window: &WebviewWindow) {
    let window = window.clone();
    tauri::async_runtime::spawn(async move {
        if may_close(&window, Deed::Close, true).await {
            close_now(&window);
        }
    });
}

/// Whether a window's page has nothing to lose, or somebody insists, which only they can do and not something that goes on
/// by itself. One that has comes to the front and asks them itself.
pub async fn may_close(window: &WebviewWindow, deed: Deed, insisting: bool) -> bool {
    let held = &window.state::<Hub>().held;
    if insisting && held.is_insisted_on(window.label(), deed, Instant::now()) {
        return true;
    }
    let may_close = has_nothing_to_lose(window).await;
    if !may_close {
        held.hold(window.label(), deed, Instant::now());
        if let Err(error) = show(window) {
            log::warn!("Could not bring {} to the front: {error}", window.label());
        }
    }
    may_close
}

async fn has_nothing_to_lose(window: &WebviewWindow) -> bool {
    let (answer, mut answers) = mpsc::channel(1);
    let asked = window.eval_with_callback(MAY_CLOSE, move |may_close| {
        // There is one answer, and nobody waits for a late one.
        let _ = answer.try_send(may_close != "false");
    });
    if let Err(error) = asked {
        log::warn!("The page of {} cannot be asked: {error}", window.label());
        return true;
    }
    let answer = timeout(CLOSE_PATIENCE, answers.recv()).await;
    answer.ok().flatten().unwrap_or_else(|| {
        log::warn!(
            "The page of {} hangs, so nobody waits for it",
            window.label()
        );
        true
    })
}

fn close_now(window: &WebviewWindow) {
    if let Err(error) = window.destroy() {
        log::error!("Could not close {}: {error}", window.label());
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const LAYOUT: Size = size(1280.0, 800.0);

    const fn size(width: f64, height: f64) -> Size {
        Size { width, height }
    }

    #[test]
    fn a_window_names_its_network() {
        let id = Uuid::from_u128(7);
        assert_eq!(network_of(&label(id)), Some(id));
        assert_eq!(network_of(NETWORKS), None);
        assert_eq!(network_of("network-x"), None);
    }

    #[test]
    fn the_smallest_layout_is_there() {
        assert_eq!(smallest_layout().expect("the tokens"), LAYOUT);
    }

    #[test]
    fn a_title_bar_inside_the_window_is_added() {
        let window = size(1600.0, 1000.0);
        let smallest = smallest_inner(LAYOUT, 968.0, window, window, size(2560.0, 1400.0));
        assert_eq!(smallest, size(1280.0, 832.0));
    }

    #[test]
    fn no_window_has_to_be_larger_than_its_screen() {
        let (inner, outer) = (size(1200.0, 700.0), size(1216.0, 739.0));
        let smallest = smallest_inner(LAYOUT, 700.0, inner, outer, size(1366.0, 728.0));
        assert_eq!(smallest, size(1280.0, 689.0));
    }
}

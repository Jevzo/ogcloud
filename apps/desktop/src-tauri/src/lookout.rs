//! Watches every network of the list and passes on what it hears: to the tray, to the list and as notifications.

use std::{collections::HashMap, sync::Mutex};

use tauri::{AppHandle, Emitter, Manager, async_runtime::JoinHandle};
use tauri_plugin_log::log;
use tokio::time::Instant;
use uuid::Uuid;

use crate::{
    api::Api,
    hub::{Hub, lock},
    networks::Network,
    notices::Reporter,
    notifications,
    refusal::Refusal,
    tray,
    watch::{News, Pace, Standing, watch},
    windows,
};

/// The app's own pages read the networks again when they hear it (src/app.ts).
const NETWORKS_CHANGED: &str = "networks-changed";

#[derive(Default)]
pub struct Lookout(Mutex<HashMap<Uuid, Watched>>);

struct Watched {
    standing: Standing,
    watcher: JoinHandle<()>,
}

impl Lookout {
    pub fn standing(&self, id: Uuid) -> Standing {
        let watched = lock(&self.0);
        watched
            .get(&id)
            .map_or_else(Standing::default, |watched| watched.standing.clone())
    }

    /// Whether that is any different from before.
    fn hears(&self, id: Uuid, standing: Standing) -> bool {
        let mut watched = lock(&self.0);
        match watched.get_mut(&id) {
            Some(watched) if watched.standing != standing => {
                watched.standing = standing;
                true
            }
            _ => false,
        }
    }

    pub fn forget(&self, id: Uuid) {
        if let Some(watched) = lock(&self.0).remove(&id) {
            watched.watcher.abort();
        }
    }
}

/// Watches a network until it is forgotten.
pub fn start(app: &AppHandle, network: &Network) -> Result<(), Refusal> {
    let hub = app.state::<Hub>();
    let session = hub.session(network.id)?;
    let api = Api::new(network.origin.clone(), session.clone())?;
    let (id, reporter, teller) = (network.id, Mutex::new(Reporter::default()), app.clone());
    let tell = move |news| hear(&teller, id, &reporter, news);
    // Locked until it is in the list, so its first news finds it there.
    let mut watched = lock(&hub.lookout.0);
    let watcher = tauri::async_runtime::spawn(watch(session, api, Pace::default(), tell));
    let standing = Standing::default();
    watched.insert(id, Watched { standing, watcher });
    Ok(())
}

pub fn start_all(app: &AppHandle, networks: &[Network]) {
    for network in networks {
        if let Err(refusal) = start(app, network) {
            log::error!("{} is not watched: {refusal:?}", network.origin);
        }
    }
}

fn hear(app: &AppHandle, id: Uuid, reporter: &Mutex<Reporter>, news: News) {
    for notice in lock(reporter).hear(&news, Instant::now()) {
        notifications::tell(app, id, &notice);
    }
    if let News::Standing(standing) = news
        && app.state::<Hub>().lookout.hears(id, standing)
    {
        show_changes(app);
    }
}

/// Has the tray and the list show the networks as they are now.
pub fn show_changes(app: &AppHandle) {
    tray::refresh(app);
    if let Err(error) = app.emit_to(windows::NETWORKS, NETWORKS_CHANGED, ()) {
        log::warn!("The list of networks shows something old: {error}");
    }
}

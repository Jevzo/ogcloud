//! Looks for newer versions of the app, and puts one in this one's place once somebody asks for it (D-0319).

use std::{sync::Mutex, time::Duration};

use serde::Serialize;
use tauri::{AppHandle, Emitter, Manager};
use tauri_plugin_log::log;
use tauri_plugin_updater::{Error, Update, UpdaterExt};
use tokio::time::sleep;

use crate::{
    hub::{Hub, lock},
    notifications,
    quit::{Ending, end},
    refusal::explained,
    tray,
    windows::{self, OwnPage},
};

const LOOK_EVERY: Duration = Duration::from_secs(6 * 60 * 60);
/// Until an answer starts, and between two pieces of it; a whole download may take as long as it needs.
const PATIENCE: Duration = Duration::from_secs(30);
/// The app's own pages read the update again when they hear it (src/app.ts).
const UPDATE_CHANGED: &str = "update-changed";

/// The newer version there is, if any. It is generic only for the tests, which cannot make an `Update`.
pub struct Updates<U = Update>(Mutex<Option<Newer<U>>>);

struct Newer<U> {
    version: String,
    update: U,
    stage: Stage,
}

enum Stage {
    Found,
    Fetching,
    /// Its signature is checked.
    Fetched(Vec<u8>),
    Failed(String),
}

/// A newer version for the app's own pages.
#[derive(Debug, Eq, PartialEq, Serialize)]
pub struct Offer {
    version: String,
    #[serde(flatten)]
    state: State,
}

#[derive(Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", tag = "state")]
enum State {
    Ready,
    Fetching,
    Failed { reason: String },
}

impl<U> Default for Updates<U> {
    fn default() -> Self {
        Self(Mutex::default())
    }
}

impl<U: Clone> Updates<U> {
    pub fn offer(&self) -> Option<Offer> {
        lock(&self.0).as_ref().map(|newer| Offer {
            version: newer.version.clone(),
            state: match &newer.stage {
                Stage::Found | Stage::Fetched(_) => State::Ready,
                Stage::Fetching => State::Fetching,
                Stage::Failed(reason) => State::Failed {
                    reason: reason.clone(),
                },
            },
        })
    }

    pub fn version(&self) -> Option<String> {
        lock(&self.0).as_ref().map(|newer| newer.version.clone())
    }

    /// Whether that version is news. One that is on its way already is left alone.
    fn found(&self, version: &str, update: U) -> bool {
        let mut newer = lock(&self.0);
        if let Some(known) = newer.as_ref()
            && (known.version == version || matches!(known.stage, Stage::Fetching))
        {
            return false;
        }
        *newer = Some(Newer {
            version: version.to_owned(),
            update,
            stage: Stage::Found,
        });
        true
    }

    /// What has to be fetched now: nothing if it is here already, or on its way.
    fn begin(&self) -> Option<U> {
        let mut newer = lock(&self.0);
        let newer = newer.as_mut()?;
        if matches!(newer.stage, Stage::Fetching | Stage::Fetched(_)) {
            return None;
        }
        newer.stage = Stage::Fetching;
        Some(newer.update.clone())
    }

    fn is_here(&self) -> bool {
        let newer = lock(&self.0);
        let stage = newer.as_ref().map(|newer| &newer.stage);
        matches!(stage, Some(Stage::Fetched(_)))
    }

    /// For whoever comes first. Once it is taken, it counts as on its way.
    fn take(&self) -> Option<(U, Vec<u8>)> {
        let mut newer = lock(&self.0);
        let newer = newer.as_mut()?;
        match std::mem::replace(&mut newer.stage, Stage::Fetching) {
            Stage::Fetched(package) => Some((newer.update.clone(), package)),
            other => {
                newer.stage = other;
                None
            }
        }
    }

    fn goes_on(&self, stage: Stage) {
        if let Some(newer) = lock(&self.0).as_mut() {
            newer.stage = stage;
        }
    }
}

/// Looks now and then, for as long as the app runs.
pub async fn look_out(app: AppHandle) {
    loop {
        match look(&app).await {
            // Only what is published knows where to ask (.github/workflows/publish.yml).
            Err(Error::EmptyEndpoints) => return,
            Err(error) => log::info!("Could not look for a newer version: {}", explained(&error)),
            Ok(()) => {}
        }
        sleep(LOOK_EVERY).await;
    }
}

async fn look(app: &AppHandle) -> Result<(), Error> {
    let updater = app
        .updater_builder()
        .configure_client(|client| client.connect_timeout(PATIENCE).read_timeout(PATIENCE))
        .build()?;
    let Some(update) = updater.check().await? else {
        return Ok(());
    };
    let version = update.version.clone();
    if app.state::<Hub>().updates.found(&version, update) {
        log::info!("Version {version} is there");
        notifications::tell_update(app, &version);
        show_changes(app);
    }
    Ok(())
}

/// Fetches the newer version, if it is not here yet, and ends the app to put it in, which a page with something to lose
/// can still prevent.
pub async fn update(app: &AppHandle) {
    let hub = app.state::<Hub>();
    if let Some(update) = hub.updates.begin() {
        show_changes(app);
        match update.download(|_, _| {}, || {}).await {
            Ok(package) => hub.updates.goes_on(Stage::Fetched(package)),
            Err(error) => failed(app, &error),
        }
        show_changes(app);
    }
    if hub.updates.is_here() {
        end(app, Ending::Update);
    }
}

/// Puts what was fetched in this version's place and starts it. On Windows an installer does both and this never returns.
pub fn install(app: &AppHandle) -> tauri::Result<()> {
    let hub = app.state::<Hub>();
    let Some((update, package)) = hub.updates.take() else {
        return Ok(());
    };
    match update.install(package) {
        Ok(()) => app.request_restart(),
        Err(error) => {
            hub.set_ending(None);
            failed(app, &error);
            show_changes(app);
            windows::show_own(app, OwnPage::Networks)?;
        }
    }
    Ok(())
}

fn failed(app: &AppHandle, error: &Error) {
    let reason = explained(error);
    log::error!("The update did not go through: {reason}");
    app.state::<Hub>().updates.goes_on(Stage::Failed(reason));
}

fn show_changes(app: &AppHandle) {
    tray::refresh(app);
    if let Err(error) = app.emit_to(windows::NETWORKS, UPDATE_CHANGED, ()) {
        log::warn!("The app's own pages show an old update: {error}");
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn offered(updates: &Updates<u8>) -> serde_json::Value {
        json!(updates.offer())
    }

    #[test]
    fn a_version_is_news_once() {
        let updates = Updates::default();
        assert_eq!(offered(&updates), json!(null));
        assert!(updates.found("2.0.0", 1));
        assert!(!updates.found("2.0.0", 1));
        assert!(updates.found("2.0.1", 2));
        assert_eq!(
            offered(&updates),
            json!({"version": "2.0.1", "state": "ready"})
        );
    }

    #[test]
    fn it_is_fetched_once_and_taken_once() {
        let updates = Updates::default();
        assert_eq!(updates.begin(), None);
        updates.found("2.0.0", 1);
        assert_eq!(updates.begin(), Some(1));
        assert_eq!(updates.begin(), None);
        assert!(!updates.is_here());
        assert_eq!(updates.take(), None);
        assert_eq!(
            offered(&updates),
            json!({"version": "2.0.0", "state": "fetching"})
        );

        updates.goes_on(Stage::Fetched(vec![7]));
        assert_eq!(updates.begin(), None);
        assert!(updates.is_here());
        assert_eq!(updates.take(), Some((1, vec![7])));
        assert_eq!(updates.take(), None);
    }

    #[test]
    fn what_is_on_its_way_is_not_replaced() {
        let updates = Updates::default();
        updates.found("2.0.0", 1);
        updates.begin();
        assert!(!updates.found("2.0.1", 2));
        updates.goes_on(Stage::Fetched(vec![7]));
        assert!(updates.found("2.0.1", 2));
        assert!(!updates.is_here());
    }

    #[test]
    fn what_failed_can_be_tried_again() {
        let updates = Updates::default();
        updates.found("2.0.0", 1);
        updates.begin();
        updates.goes_on(Stage::Failed("no answer".to_owned()));
        assert_eq!(
            offered(&updates),
            json!({"version": "2.0.0", "state": "failed", "reason": "no answer"})
        );
        assert_eq!(updates.begin(), Some(1));
    }
}

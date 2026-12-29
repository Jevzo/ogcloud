//! Shows notices as the system's notifications, and follows a click on one.

use std::{
    collections::VecDeque,
    path::PathBuf,
    sync::{
        Mutex,
        atomic::{AtomicI32, Ordering},
    },
};

use tauri::{AppHandle, Manager};
use tauri_plugin_log::log;
use tauri_plugin_notification::NotificationExt;
use tauri_plugin_opener::OpenerExt;
use tokio::time::Instant;
use uuid::Uuid;

use crate::{
    hub::{Hub, lock},
    notices::Notice,
    refusal::Refusal,
    texts::cut,
    windows::{self, OwnPage},
};

/// A click on an older notification only does nothing.
const REMEMBERED: usize = 50;
/// The systems show about this much of one.
const LONGEST: usize = 200;

/// What a click on each of the last notifications leads to.
#[derive(Default)]
struct Shown {
    last: AtomicI32,
    clicks: Mutex<VecDeque<(i32, Click)>>,
}

#[derive(Clone)]
enum Click {
    Network(Uuid, Option<String>),
    File(PathBuf),
    /// To where an update can be put in.
    Networks,
}

pub fn set_up(app: &AppHandle) -> Result<(), tauri_plugin_notification::Error> {
    app.manage(Shown::default());
    let clicked = app.clone();
    app.notification().on_action(move |action| {
        let Some(id) = action.notification().map(|notification| notification.id()) else {
            return;
        };
        let shown = clicked.state::<Shown>();
        let click = lock(&shown.clicks)
            .iter()
            .find(|(known, _)| *known == id)
            .cloned();
        if let Some((_, click)) = click {
            windows::later(&clicked, |app| follow(app, click));
        }
    })
}

/// Tells somebody about a network, unless they do not want to know or look at its window right now.
pub fn tell(app: &AppHandle, id: Uuid, notice: &Notice) {
    if !app.state::<Hub>().is_in_front(id) {
        show(app, id, notice, Click::Network(id, notice.page()));
    }
}

/// Tells how a download ended, which no window shows.
pub fn tell_download(app: &AppHandle, id: Uuid, file: PathBuf, complete: bool) {
    let name = file.file_name().unwrap_or(file.as_os_str());
    let name = name.to_string_lossy().into_owned();
    if complete {
        show(app, id, &Notice::Downloaded(name), Click::File(file));
    } else {
        show(
            app,
            id,
            &Notice::DownloadFailed(name),
            Click::Network(id, None),
        );
    }
}

pub fn tell_update(app: &AppHandle, version: &str) {
    let text = app.state::<Hub>().texts.update_notice(version);
    put(app, &app.package_info().name, &text, Click::Networks);
}

fn show(app: &AppHandle, id: Uuid, notice: &Notice, click: Click) {
    let hub = app.state::<Hub>();
    // One that was removed meanwhile has nothing to say any more.
    let Ok(network) = hub.network(id) else {
        return;
    };
    if network.wishes.include(notice)
        && notice
            .allowance(&hub.allowances)
            .is_none_or(|allowance| allowance.take(id, Instant::now()))
    {
        put(app, &network.name, &hub.texts.notice(notice), click);
    }
}

fn put(app: &AppHandle, title: &str, text: &str, click: Click) {
    let shown = app.state::<Shown>();
    let number = shown.last.fetch_add(1, Ordering::Relaxed);
    let mut clicks = lock(&shown.clicks);
    clicks.push_back((number, click));
    if clicks.len() > REMEMBERED {
        clicks.pop_front();
    }
    drop(clicks);
    let notification = app.notification().builder().id(number);
    if let Err(error) = notification.title(title).body(plain(text)).show() {
        log::warn!("A notification was not shown: {error}");
    }
}

fn follow(app: &AppHandle, click: Click) -> Result<(), Refusal> {
    match click {
        Click::Network(id, page) => {
            let network = app.state::<Hub>().network(id)?;
            Ok(windows::open_network(app, &network, page.as_deref())?)
        }
        Click::File(file) => Ok(app.opener().reveal_item_in_dir(file)?),
        Click::Networks => Ok(windows::show_own(app, OwnPage::Networks)?),
    }
}

/// A network's own words as text and nothing else: nothing that turns the rest around, and no page of it.
fn plain(text: &str) -> String {
    let text: String = text
        .chars()
        .filter(|sign| !turns_text(*sign))
        .map(|sign| if sign.is_control() { ' ' } else { sign })
        .collect();
    let text = cut(&text, LONGEST);
    // Only Linux's notifications read markup, links included.
    if cfg!(target_os = "linux") {
        escaped(&text)
    } else {
        text
    }
}

fn turns_text(sign: char) -> bool {
    matches!(
        sign,
        '\u{061C}' | '\u{200E}' | '\u{200F}' | '\u{202A}'..='\u{202E}' | '\u{2066}'..='\u{2069}'
    )
}

fn escaped(text: &str) -> String {
    text.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_a_network_sends_is_shown_as_text() {
        assert_eq!(plain("lobby\nis \u{202E}full"), "lobby is full");
        assert_eq!(plain(&"x".repeat(LONGEST)).chars().count(), LONGEST);
        let long = plain(&"x".repeat(LONGEST * 2));
        assert_eq!(long.chars().count(), LONGEST);
        assert!(long.ends_with('…'));
    }

    #[test]
    fn markup_loses_its_meaning() {
        assert_eq!(
            escaped("<a href=\"x\">Q&A</a>"),
            "&lt;a href=\"x\"&gt;Q&amp;A&lt;/a&gt;"
        );
    }
}

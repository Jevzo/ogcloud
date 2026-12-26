//! The tray icon and its menu: how every network stands, and the way to it.

use std::sync::Mutex;

use tauri::{
    AppHandle, Manager, Wry,
    image::Image,
    include_image,
    menu::{CheckMenuItem, IsMenuItem, Menu, MenuItem, PredefinedMenuItem, Submenu},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
};
use tauri_plugin_log::log;
use uuid::Uuid;

use crate::{
    choice::Choice,
    hub::{Hub, lock},
    networks::Network,
    texts::{Texts, TrayTexts},
    watch::Standing,
    windows,
};

const TRAY: &str = "ogcloud";
/// Windows cuts a longer tooltip off in the middle of a word.
const LONGEST_TOOLTIP: usize = 120;

/// macOS draws the menu bar in one colour; the other systems' bars may be light or dark.
const CALM: Image<'_> = if cfg!(target_os = "macos") {
    include_image!("./icons/tray/template.png")
} else {
    include_image!("./icons/tray/coloured.png")
};
const TROUBLED: Image<'_> = if cfg!(target_os = "macos") {
    include_image!("./icons/tray/template-attention.png")
} else {
    include_image!("./icons/tray/coloured-attention.png")
};

/// What the menu shows now, so that only a change draws it again.
#[derive(Default)]
struct Shown(Mutex<Contents>);

#[derive(Default, Eq, PartialEq)]
struct Contents {
    entries: Vec<Entry>,
    /// The newer version there is.
    update: Option<String>,
}

impl Contents {
    fn troubled(&self) -> bool {
        self.entries.iter().any(|entry| entry.troubled)
    }
}

/// One network in the menu.
#[derive(Clone, Debug, Eq, PartialEq)]
struct Entry {
    id: Uuid,
    name: String,
    headline: String,
    details: Vec<String>,
    problems: Option<String>,
    tells: bool,
    troubled: bool,
}

impl Entry {
    fn new(network: &Network, standing: &Standing, texts: &Texts) -> Self {
        let summary = match standing {
            Standing::Online(summary) => summary.as_ref(),
            _ => None,
        };
        let problems = summary.map_or(0, |summary| summary.problems.len());
        Self {
            id: network.id,
            name: network.name.clone(),
            headline: texts.headline(standing),
            details: summary.map_or_else(Vec::new, |summary| texts.details(summary)),
            problems: (problems > 0).then(|| texts.problems(problems)),
            tells: network.wishes.on,
            troubled: problems > 0 || *standing == Standing::Lost,
        }
    }

    fn title(&self) -> String {
        format!("{}: {}", self.name, self.headline)
    }

    fn items(
        &self,
        app: &AppHandle,
        texts: &TrayTexts,
    ) -> tauri::Result<Vec<Box<dyn IsMenuItem<Wry>>>> {
        let mut items: Vec<Box<dyn IsMenuItem<Wry>>> = Vec::new();
        for line in std::iter::once(&self.headline).chain(&self.details) {
            items.push(Box::new(fact(app, line)?));
        }
        if let Some(problems) = &self.problems {
            items.push(Box::new(
                Choice::Problems(self.id).item(app, problems, None)?,
            ));
        }
        items.push(Box::new(PredefinedMenuItem::separator(app)?));
        items.push(Box::new(Choice::Open(self.id).item(
            app,
            &texts.open,
            None,
        )?));
        items.push(Box::new(CheckMenuItem::with_id(
            app,
            Choice::Notifications(self.id).id(),
            &texts.notifications,
            true,
            self.tells,
            None::<&str>,
        )?));
        Ok(items)
    }
}

/// Puts the icon into the tray. Without one the app still works, but does not run on unseen.
pub fn set_up(app: &AppHandle) -> tauri::Result<()> {
    app.manage(Shown::default());
    let menu = menu(app, &Contents::default())?;
    TrayIconBuilder::with_id(TRAY)
        .icon_templated(CALM)
        .menu(&menu)
        // On Windows a left click opens the app, and only the right one its menu.
        .show_menu_on_left_click(cfg!(not(windows)))
        .on_tray_icon_event(|tray, event| {
            if cfg!(windows)
                && let TrayIconEvent::Click {
                    button: MouseButton::Left,
                    button_state: MouseButtonState::Up,
                    ..
                } = event
            {
                windows::later(tray.app_handle(), |app| Ok(windows::show_start(app)?));
            }
        })
        .build(app)?;
    Ok(())
}

pub fn is_there(app: &AppHandle) -> bool {
    app.tray_by_id(TRAY).is_some()
}

/// Draws the menu again if something in it changed.
pub fn refresh(app: &AppHandle) {
    let here = app.clone();
    // Only ever there, so nobody waits for the main thread with the entries locked.
    let sent = app.run_on_main_thread(move || {
        if let Err(error) = draw(&here) {
            log::warn!("The tray shows something old: {error}");
        }
    });
    if let Err(error) = sent {
        log::warn!("The tray was not drawn again: {error}");
    }
}

fn draw(app: &AppHandle) -> tauri::Result<()> {
    let Some(tray) = app.tray_by_id(TRAY) else {
        return Ok(());
    };
    let hub = app.state::<Hub>();
    let entry = |(network, standing): &(_, _)| Entry::new(network, standing, &hub.texts);
    let contents = Contents {
        entries: hub.standings().iter().map(entry).collect(),
        update: hub.updates.version(),
    };
    let shown = app.state::<Shown>();
    let mut shown = lock(&shown.0);
    if *shown == contents {
        return Ok(());
    }
    tray.set_menu(Some(menu(app, &contents)?))?;
    tray.set_tooltip(Some(tooltip(&contents.entries)))?;
    if shown.troubled() != contents.troubled() {
        let icon = if contents.troubled() { TROUBLED } else { CALM };
        tray.set_icon_templated(Some(icon))?;
    }
    *shown = contents;
    Ok(())
}

/// A single network stands in the menu itself, several have a submenu each.
fn menu(app: &AppHandle, contents: &Contents) -> tauri::Result<Menu<Wry>> {
    let entries = contents.entries.as_slice();
    let hub = app.state::<Hub>();
    let texts = hub.texts.tray();
    let menu = Menu::new(app)?;
    if let [only] = entries {
        menu.append(&fact(app, &only.name)?)?;
        for item in only.items(app, texts)? {
            menu.append(&*item)?;
        }
    }
    if let [_, _, ..] = entries {
        for entry in entries {
            let submenu = Submenu::new(app, entry.title(), true)?;
            for item in entry.items(app, texts)? {
                submenu.append(&*item)?;
            }
            menu.append(&submenu)?;
        }
    }
    if !entries.is_empty() {
        menu.append(&PredefinedMenuItem::separator(app)?)?;
    }
    menu.append(&Choice::Networks.item(app, &texts.networks, None)?)?;
    menu.append(&Choice::Settings.item(app, &texts.settings, None)?)?;
    menu.append(&PredefinedMenuItem::separator(app)?)?;
    if let Some(version) = &contents.update {
        menu.append(&Choice::Update.item(app, &texts.update(version), None)?)?;
    }
    menu.append(&Choice::Quit.item(app, &texts.quit, None)?)?;
    Ok(menu)
}

/// A line that says something and does nothing.
fn fact(app: &AppHandle, text: &str) -> tauri::Result<MenuItem<Wry>> {
    MenuItem::new(app, text, false, None::<&str>)
}

fn tooltip(entries: &[Entry]) -> String {
    let lines: Vec<_> = entries.iter().map(Entry::title).collect();
    let text = lines.join("\n");
    if text.chars().count() <= LONGEST_TOOLTIP {
        return text;
    }
    let cut: String = text.chars().take(LONGEST_TOOLTIP - 1).collect();
    format!("{cut}…")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{notices::Wishes, origin::Origin, watch::Summary};

    fn entry(standing: &Standing) -> Entry {
        let network = Network {
            id: Uuid::from_u128(1),
            name: "Mine".to_owned(),
            origin: Origin::parse("one.example").expect("an address"),
            wishes: Wishes::default(),
        };
        Entry::new(&network, standing, &Texts::load().expect("the catalogs"))
    }

    #[test]
    fn a_network_shows_what_it_counts_and_what_is_wrong() {
        let entry = entry(&Standing::Online(Some(Summary {
            players: 12,
            max_players: 1000,
            servers: 4,
            maintenance: true,
            problems: vec!["NO_LEADER".to_owned()],
        })));
        assert_eq!(entry.title(), "Mine: 12 of 1,000 players");
        assert_eq!(entry.details, ["4 servers running", "In maintenance"]);
        assert_eq!(entry.problems.as_deref(), Some("1 problem needs attention"));
        assert!(entry.troubled);
    }

    #[test]
    fn only_a_lost_network_is_trouble_without_a_summary() {
        for (standing, troubled) in [
            (Standing::Connecting, false),
            (Standing::SignedOut, false),
            (Standing::Online(None), false),
            (Standing::Lost, true),
        ] {
            assert_eq!(entry(&standing).troubled, troubled, "{standing:?}");
        }
    }

    #[test]
    fn a_long_tooltip_is_cut() {
        let entries = vec![entry(&Standing::Lost); 20];
        assert_eq!(tooltip(&entries).chars().count(), LONGEST_TOOLTIP);
        assert_eq!(tooltip(&entries[..1]), "Mine: No answer");
    }
}

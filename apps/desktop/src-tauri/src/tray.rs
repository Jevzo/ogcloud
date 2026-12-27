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

use crate::{
    choice::Choice,
    hub::{Hub, lock},
    networks::Network,
    texts::{Texts, cut},
    updates::{Offer, State},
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

/// The menu as it is now. Its items stay the same while only their words change, so an open menu stays open.
#[derive(Default)]
struct Shown(Mutex<Drawn>);

#[derive(Default)]
struct Drawn {
    contents: Contents,
    items: Vec<Item>,
}

/// All that the tray says.
#[derive(Debug, Default, Eq, PartialEq)]
struct Contents {
    lines: Vec<Line>,
    tooltip: String,
    troubled: bool,
}

/// One line of the menu.
#[derive(Clone, Debug, Eq, PartialEq)]
enum Line {
    /// Says something and does nothing.
    Fact(String),
    Pick(Choice, String),
    Switch(Choice, String, bool),
    Gap,
    Menu(String, Vec<Line>),
}

/// A line as the system has it.
enum Item {
    Plain(MenuItem<Wry>),
    Switch(CheckMenuItem<Wry>),
    Gap(PredefinedMenuItem<Wry>),
    Menu(Submenu<Wry>, Vec<Item>),
}

impl Contents {
    /// A single network stands in the menu itself, several have a submenu each.
    fn new(standings: &[(Network, Standing)], offer: Option<&Offer>, texts: &Texts) -> Self {
        let own = texts.tray();
        let mut lines = match standings {
            [] => Vec::new(),
            [(network, standing)] => {
                let mut lines = vec![Line::Fact(network.name.clone())];
                lines.extend(about(network, standing, texts));
                lines
            }
            several => several
                .iter()
                .map(|(network, standing)| {
                    let title = title(network, standing, texts);
                    Line::Menu(title, about(network, standing, texts))
                })
                .collect(),
        };
        if !standings.is_empty() {
            lines.push(Line::Gap);
        }
        lines.extend([
            Line::Pick(Choice::Networks, own.networks.clone()),
            Line::Pick(Choice::Settings, own.settings.clone()),
            Line::Gap,
        ]);
        lines.extend(offer.map(|Offer { version, state }| match state {
            State::Fetching => Line::Fact(own.updating(version)),
            State::Ready | State::Failed { .. } => Line::Pick(Choice::Update, own.update(version)),
        }));
        lines.push(Line::Pick(Choice::Quit, own.quit.clone()));
        let titles: Vec<_> = standings
            .iter()
            .map(|(network, standing)| title(network, standing, texts))
            .collect();
        Self {
            lines,
            tooltip: cut(&titles.join("\n"), LONGEST_TOOLTIP),
            troubled: standings.iter().any(|(_, standing)| troubles(standing)),
        }
    }
}

fn title(network: &Network, standing: &Standing, texts: &Texts) -> String {
    format!("{}: {}", network.name, texts.headline(standing))
}

/// How one network stands, and what there is to do about it.
fn about(network: &Network, standing: &Standing, texts: &Texts) -> Vec<Line> {
    let own = texts.tray();
    let mut lines = vec![Line::Fact(texts.headline(standing))];
    if let Standing::Online(Some(summary)) = standing {
        lines.extend(texts.details(summary).into_iter().map(Line::Fact));
        if !summary.problems.is_empty() {
            let problems = texts.problems(summary.problems.len());
            lines.push(Line::Pick(Choice::Problems(network.id), problems));
        }
    }
    lines.extend([
        Line::Gap,
        Line::Pick(Choice::Open(network.id), own.open.clone()),
        Line::Switch(
            Choice::Notifications(network.id),
            own.notifications.clone(),
            network.wishes.on,
        ),
    ]);
    lines
}

fn troubles(standing: &Standing) -> bool {
    match standing {
        Standing::Lost => true,
        Standing::Online(Some(summary)) => !summary.problems.is_empty(),
        _ => false,
    }
}

/// Whether two menus differ in nothing but their words.
fn differ_in_words(lines: &[Line], others: &[Line]) -> bool {
    let alike = |(line, other): (&Line, &Line)| match (line, other) {
        (Line::Fact(_), Line::Fact(_)) | (Line::Gap, Line::Gap) => true,
        (Line::Pick(choice, _), Line::Pick(other, _))
        | (Line::Switch(choice, ..), Line::Switch(other, ..)) => choice == other,
        (Line::Menu(_, lines), Line::Menu(_, others)) => differ_in_words(lines, others),
        _ => false,
    };
    lines.len() == others.len() && lines.iter().zip(others).all(alike)
}

impl Item {
    fn new(app: &AppHandle, line: &Line) -> tauri::Result<Self> {
        Ok(match line {
            Line::Fact(text) => {
                Self::Plain(MenuItem::new(app, literal(text), false, None::<&str>)?)
            }
            Line::Pick(choice, text) => Self::Plain(choice.item(app, &literal(text), None)?),
            Line::Switch(choice, text, on) => {
                let (id, text) = (choice.id(), literal(text));
                Self::Switch(CheckMenuItem::with_id(
                    app,
                    id,
                    text,
                    true,
                    *on,
                    None::<&str>,
                )?)
            }
            Line::Gap => Self::Gap(PredefinedMenuItem::separator(app)?),
            Line::Menu(text, lines) => {
                let items = Self::all(app, lines)?;
                let menu = Submenu::new(app, literal(text), true)?;
                for item in &items {
                    menu.append(item.native())?;
                }
                Self::Menu(menu, items)
            }
        })
    }

    fn all(app: &AppHandle, lines: &[Line]) -> tauri::Result<Vec<Self>> {
        lines.iter().map(|line| Self::new(app, line)).collect()
    }

    fn native(&self) -> &dyn IsMenuItem<Wry> {
        match self {
            Self::Plain(item) => item,
            Self::Switch(item) => item,
            Self::Gap(item) => item,
            Self::Menu(menu, _) => menu,
        }
    }

    /// Has it say what a line of its kind says.
    fn say(&self, line: &Line) -> tauri::Result<()> {
        match (self, line) {
            (Self::Plain(item), Line::Fact(text) | Line::Pick(_, text)) => {
                item.set_text(literal(text))
            }
            (Self::Switch(item), Line::Switch(_, text, on)) => {
                item.set_text(literal(text))?;
                item.set_checked(*on)
            }
            (Self::Menu(menu, items), Line::Menu(text, lines)) => {
                menu.set_text(literal(text))?;
                Self::say_all(items, lines)
            }
            _ => Ok(()),
        }
    }

    fn say_all(items: &[Self], lines: &[Line]) -> tauri::Result<()> {
        items
            .iter()
            .zip(lines)
            .try_for_each(|(item, line)| item.say(line))
    }
}

/// Menus take a single & for the mark of a key.
fn literal(text: &str) -> String {
    text.replace('&', "&&")
}

/// Puts the icon into the tray. Without one the app still works, but does not run on unseen.
pub fn set_up(app: &AppHandle) -> tauri::Result<()> {
    app.manage(Shown::default());
    let menu = Menu::new(app)?;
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
    let offer = hub.updates.offer();
    let contents = Contents::new(&hub.standings(), offer.as_ref(), &hub.texts);
    let shown = app.state::<Shown>();
    let mut shown = lock(&shown.0);
    if shown.contents == contents {
        return Ok(());
    }
    if differ_in_words(&shown.contents.lines, &contents.lines) {
        Item::say_all(&shown.items, &contents.lines)?;
    } else {
        let menu = Menu::new(app)?;
        shown.items = Item::all(app, &contents.lines)?;
        for item in &shown.items {
            menu.append(item.native())?;
        }
        tray.set_menu(Some(menu))?;
    }
    tray.set_tooltip(Some(&contents.tooltip))?;
    if shown.contents.troubled != contents.troubled {
        let icon = if contents.troubled { TROUBLED } else { CALM };
        tray.set_icon_templated(Some(icon))?;
    }
    shown.contents = contents;
    Ok(())
}

#[cfg(test)]
mod tests {
    use uuid::Uuid;

    use super::*;
    use crate::{notices::Wishes, origin::Origin, watch::Summary};

    fn network(number: u128) -> Network {
        Network {
            id: Uuid::from_u128(number),
            name: format!("Net {number}"),
            origin: Origin::parse("one.example").expect("an address"),
            wishes: Wishes::default(),
        }
    }

    fn online(players: i32, problems: &[&str]) -> Standing {
        Standing::Online(Some(Summary {
            players,
            max_players: 1000,
            servers: 4,
            maintenance: true,
            problems: problems.iter().copied().map(str::to_owned).collect(),
        }))
    }

    fn contents(standings: &[Standing], offer: Option<&Offer>) -> Contents {
        let named: Vec<_> = (1..).map(network).zip(standings.iter().cloned()).collect();
        Contents::new(&named, offer, &Texts::load().expect("the catalogs"))
    }

    fn fact(text: &str) -> Line {
        Line::Fact(text.to_owned())
    }

    fn pick(choice: Choice, text: &str) -> Line {
        Line::Pick(choice, text.to_owned())
    }

    #[test]
    fn a_network_shows_what_it_counts_and_what_is_wrong() {
        let id = Uuid::from_u128(1);
        let contents = contents(&[online(12, &["NO_LEADER"])], None);
        assert_eq!(
            contents.lines,
            [
                fact("Net 1"),
                fact("12 of 1,000 players"),
                fact("4 servers running"),
                fact("In maintenance"),
                pick(Choice::Problems(id), "1 problem needs attention"),
                Line::Gap,
                pick(Choice::Open(id), "Open dashboard"),
                Line::Switch(Choice::Notifications(id), "Notifications".to_owned(), true),
                Line::Gap,
                pick(Choice::Networks, "All networks"),
                pick(Choice::Settings, "Settings"),
                Line::Gap,
                pick(Choice::Quit, "Quit OgCloud"),
            ]
        );
        assert_eq!(contents.tooltip, "Net 1: 12 of 1,000 players");
        assert!(contents.troubled);
    }

    #[test]
    fn several_networks_have_a_menu_each() {
        let contents = contents(&[Standing::Lost, Standing::SignedOut], None);
        let titles: Vec<_> = contents
            .lines
            .iter()
            .filter_map(|line| match line {
                Line::Menu(title, _) => Some(title.as_str()),
                _ => None,
            })
            .collect();
        assert_eq!(titles, ["Net 1: No answer", "Net 2: Signed out"]);
        assert_eq!(contents.tooltip, titles.join("\n"));
    }

    #[test]
    fn only_a_lost_network_is_trouble_without_a_summary() {
        for (standing, troubled) in [
            (Standing::Connecting, false),
            (Standing::SignedOut, false),
            (Standing::Online(None), false),
            (online(0, &[]), false),
            (Standing::Lost, true),
        ] {
            assert_eq!(troubles(&standing), troubled, "{standing:?}");
        }
    }

    #[test]
    fn a_version_on_its_way_cannot_be_asked_for_again() {
        let offered = |state| {
            let version = "2.1.0".to_owned();
            contents(&[], Some(&Offer { version, state })).lines
        };
        assert!(offered(State::Ready).contains(&pick(Choice::Update, "Update to 2.1.0")));
        assert!(offered(State::Fetching).contains(&fact("Fetching 2.1.0")));
    }

    #[test]
    fn an_open_menu_is_only_replaced_when_its_items_change() {
        let before = contents(&[online(1, &[]), Standing::Lost], None).lines;
        let busier = contents(&[online(2, &[]), Standing::SignedOut], None).lines;
        assert_ne!(before, busier);
        assert!(differ_in_words(&before, &busier));
        for other in [
            contents(&[online(1, &["NO_LEADER"]), Standing::Lost], None),
            contents(&[online(1, &[])], None),
            contents(&[Standing::Lost, Standing::Lost], None),
        ] {
            assert!(!differ_in_words(&before, &other.lines));
        }
        let texts = Texts::load().expect("the catalogs");
        let alone = |number| Contents::new(&[(network(number), Standing::Lost)], None, &texts);
        assert!(!differ_in_words(&alone(1).lines, &alone(2).lines));
    }

    #[test]
    fn a_long_tooltip_is_cut() {
        let contents = contents(&vec![Standing::Lost; 20], None);
        assert_eq!(contents.tooltip.chars().count(), LONGEST_TOOLTIP);
    }
}

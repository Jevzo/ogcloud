use tauri::{AppHandle, Manager, Wry, menu::MenuItem};
use uuid::Uuid;

use crate::{
    hub::Hub,
    lookout,
    notices::Wish,
    quit::{Ending, end},
    refusal::Refusal,
    updates::update,
    windows::{self, OwnPage},
};

/// The dashboard's list of what is wrong with the platform.
pub const PROBLEMS_PAGE: &str = "/activity?section=alerts";

/// What somebody can pick in the tray's menu and in the menu bar of macOS.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Choice {
    Open(Uuid),
    Problems(Uuid),
    Notifications(Uuid),
    Networks,
    Settings,
    Update,
    Quit,
}

impl Choice {
    /// How a menu's item names it.
    pub fn id(self) -> String {
        match self {
            Self::Open(network) => format!("open:{network}"),
            Self::Problems(network) => format!("problems:{network}"),
            Self::Notifications(network) => format!("notifications:{network}"),
            Self::Networks => "networks".to_owned(),
            Self::Settings => "settings".to_owned(),
            Self::Update => "update".to_owned(),
            Self::Quit => "quit".to_owned(),
        }
    }

    /// None for the items the system itself takes care of.
    fn of(id: &str) -> Option<Self> {
        match id {
            "networks" => return Some(Self::Networks),
            "settings" => return Some(Self::Settings),
            "update" => return Some(Self::Update),
            "quit" => return Some(Self::Quit),
            _ => {}
        }
        let (choice, network) = id.split_once(':')?;
        let network = Uuid::parse_str(network).ok()?;
        match choice {
            "open" => Some(Self::Open(network)),
            "problems" => Some(Self::Problems(network)),
            "notifications" => Some(Self::Notifications(network)),
            _ => None,
        }
    }

    pub fn item(
        self,
        app: &AppHandle,
        text: &str,
        keys: Option<&str>,
    ) -> tauri::Result<MenuItem<Wry>> {
        MenuItem::with_id(app, self.id(), text, true, keys)
    }
}

/// Does what was picked.
pub fn chosen(app: &AppHandle, id: &str) {
    if let Some(choice) = Choice::of(id) {
        windows::later(app, move |app| follow(app, choice));
    }
}

fn follow(app: &AppHandle, choice: Choice) -> Result<(), Refusal> {
    let hub = app.state::<Hub>();
    match choice {
        Choice::Open(id) => windows::open_network(app, &hub.network(id)?, None)?,
        Choice::Problems(id) => {
            windows::open_network(app, &hub.network(id)?, Some(PROBLEMS_PAGE))?;
        }
        Choice::Notifications(id) => {
            let on = !hub.network(id)?.wishes.on;
            hub.networks().wish(id, Wish::On, on)?;
            lookout::show_changes(app);
        }
        Choice::Networks => windows::show_own(app, OwnPage::Networks)?,
        Choice::Settings => windows::show_own(app, OwnPage::Settings)?,
        Choice::Update => {
            let app = app.clone();
            tauri::async_runtime::spawn(async move {
                if !update(&app).await {
                    // Its note says how far it is, or what went wrong.
                    windows::later(&app, |app| Ok(windows::show_own(app, OwnPage::Networks)?));
                }
            });
        }
        Choice::Quit => end(app, Ending::Quit),
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_item_leads_back_to_its_choice() {
        let id = Uuid::from_u128(7);
        for choice in [
            Choice::Open(id),
            Choice::Problems(id),
            Choice::Notifications(id),
            Choice::Networks,
            Choice::Settings,
            Choice::Update,
            Choice::Quit,
        ] {
            assert_eq!(Choice::of(&choice.id()), Some(choice));
        }
        for foreign in [
            "",
            "open",
            "open:x",
            "later:00000000-0000-0000-0000-000000000007",
        ] {
            assert_eq!(Choice::of(foreign), None, "{foreign}");
        }
    }
}

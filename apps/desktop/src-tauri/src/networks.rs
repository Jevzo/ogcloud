use std::{io, path::PathBuf};

use serde::{Deserialize, Serialize};
use uuid::Uuid;

use crate::{
    notices::{Wish, Wishes},
    origin::Origin,
    stored::Stored,
};

const LONGEST_NAME: usize = 64;

/// A network this computer knows. Its address never changes, since its login and its window's data belong to it.
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
pub struct Network {
    pub id: Uuid,
    pub name: String,
    pub origin: Origin,
    #[serde(default)]
    pub wishes: Wishes,
}

#[derive(Debug, thiserror::Error)]
pub enum NetworksError {
    #[error("a network needs a name")]
    NameMissing,
    #[error("a name has at most {LONGEST_NAME} characters")]
    NameTooLong,
    #[error("this network is there already, as {0}")]
    KnownAlready(String),
    #[error("there is no such network any more")]
    Gone,
    #[error("the list of networks could not be saved")]
    Unsaved(#[from] io::Error),
}

/// The list of networks, which outlives the app.
pub struct Networks(Stored<Vec<Network>>);

impl Networks {
    pub fn open(file: PathBuf) -> io::Result<Self> {
        Stored::open(file).map(Self)
    }

    /// Whether there was a list that nobody understands, so networks may be missing in this one.
    pub fn may_lack_some(&self) -> bool {
        self.0.was_set_aside()
    }

    pub fn all(&self) -> &[Network] {
        self.0.value()
    }

    pub fn get(&self, id: Uuid) -> Result<&Network, NetworksError> {
        let network = self.all().iter().find(|network| network.id == id);
        network.ok_or(NetworksError::Gone)
    }

    pub fn add(&mut self, mut network: Network) -> Result<Network, NetworksError> {
        network.name = checked(&network.name)?;
        if let Some(known) = self.with_origin(&network.origin) {
            return Err(NetworksError::KnownAlready(known.name.clone()));
        }
        let mut changed = self.all().to_vec();
        changed.push(network.clone());
        self.0.save(changed)?;
        Ok(network)
    }

    pub fn with_origin(&self, origin: &Origin) -> Option<&Network> {
        self.all().iter().find(|network| network.origin == *origin)
    }

    pub fn rename(&mut self, id: Uuid, name: &str) -> Result<(), NetworksError> {
        let name = checked(name)?;
        self.change(id, |network| network.name = name)
    }

    pub fn wish(&mut self, id: Uuid, wish: Wish, on: bool) -> Result<(), NetworksError> {
        self.change(id, |network| network.wishes.change(wish, on))
    }

    pub fn remove(&mut self, id: Uuid) -> Result<(), NetworksError> {
        let mut changed = self.all().to_vec();
        changed.retain(|network| network.id != id);
        Ok(self.0.save(changed)?)
    }

    fn change(&mut self, id: Uuid, to: impl FnOnce(&mut Network)) -> Result<(), NetworksError> {
        let mut changed = self.all().to_vec();
        let network = changed.iter_mut().find(|network| network.id == id);
        to(network.ok_or(NetworksError::Gone)?);
        Ok(self.0.save(changed)?)
    }
}

fn checked(name: &str) -> Result<String, NetworksError> {
    let name = name.trim();
    match name.chars().count() {
        0 => Err(NetworksError::NameMissing),
        count if count > LONGEST_NAME => Err(NetworksError::NameTooLong),
        _ => Ok(name.to_owned()),
    }
}

#[cfg(test)]
mod tests {
    use tempfile::TempDir;

    use super::*;

    fn network(number: u128, name: &str, address: &str) -> Network {
        Network {
            id: Uuid::from_u128(number),
            name: name.to_owned(),
            origin: Origin::parse(address).expect("an address"),
            wishes: Wishes::default(),
        }
    }

    fn list(folder: &TempDir) -> Networks {
        Networks::open(folder.path().join("config").join("networks.json")).expect("a list")
    }

    #[test]
    fn the_list_outlives_the_app() {
        let folder = TempDir::new().expect("a folder");
        let (one, two) = (
            network(1, "One", "one.example"),
            network(2, "Two", "two.example"),
        );
        let mut networks = list(&folder);
        assert!(networks.all().is_empty());
        networks.add(one.clone()).expect("a new network");
        networks.add(two.clone()).expect("a new network");
        networks.rename(two.id, "  Zwei ").expect("a new name");
        let quiet = Wishes {
            on: false,
            ..Wishes::default()
        };
        networks
            .wish(two.id, Wish::On, false)
            .expect("another wish");
        networks.remove(one.id).expect("one less");

        let zwei = Network {
            name: "Zwei".to_owned(),
            wishes: quiet,
            ..two
        };
        assert_eq!(list(&folder).all(), [zwei]);
    }

    #[test]
    fn what_makes_no_sense_is_refused_and_changes_nothing() {
        let folder = TempDir::new().expect("a folder");
        let mut networks = list(&folder);
        let one = networks
            .add(network(1, "One", "one.example"))
            .expect("a new network");

        let again = networks.add(network(2, "Again", "https://ONE.example/"));
        assert!(matches!(again, Err(NetworksError::KnownAlready(name)) if name == "One"));
        let nameless = networks.add(network(3, "  ", "three.example"));
        assert!(matches!(nameless, Err(NetworksError::NameMissing)));
        let long = networks.rename(one.id, &"x".repeat(LONGEST_NAME + 1));
        assert!(matches!(long, Err(NetworksError::NameTooLong)));
        let gone = networks.rename(Uuid::from_u128(9), "Nine");
        assert!(matches!(gone, Err(NetworksError::Gone)));

        assert_eq!(networks.all(), [one]);
    }

    #[test]
    fn a_list_from_before_the_wishes_is_read() {
        let folder = TempDir::new().expect("a folder");
        let file = folder.path().join("networks.json");
        let id = Uuid::from_u128(1);
        let before = format!(r#"[{{"id":"{id}","name":"One","origin":"https://one.example"}}]"#);
        std::fs::write(&file, before).expect("a list");

        let networks = Networks::open(file).expect("the list");

        assert_eq!(networks.all(), [network(1, "One", "one.example")]);
    }
}

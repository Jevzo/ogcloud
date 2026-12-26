use std::{
    fs, io,
    path::{Path, PathBuf},
};

use serde::{Deserialize, Serialize};
use tauri_plugin_log::log;
use uuid::Uuid;

use crate::origin::Origin;

const LONGEST_NAME: usize = 64;

/// A network this computer knows. Its address never changes, since its login and its window's data belong to it.
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
pub struct Network {
    pub id: Uuid,
    pub name: String,
    pub origin: Origin,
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

/// The list of networks and the file it lives in.
pub struct Networks {
    file: PathBuf,
    known: Vec<Network>,
}

impl Networks {
    /// Reads the list. One that cannot be understood is set aside, so that nothing writes over it.
    pub fn open(file: PathBuf) -> io::Result<Self> {
        let known = match fs::read(&file) {
            Ok(bytes) => serde_json::from_slice(&bytes).or_else(|error| {
                log::error!("Could not read the list of networks: {error}");
                fs::rename(&file, beside(&file, "broken")).map(|()| Vec::new())
            })?,
            Err(error) if error.kind() == io::ErrorKind::NotFound => Vec::new(),
            Err(error) => return Err(error),
        };
        Ok(Self { file, known })
    }

    pub fn all(&self) -> &[Network] {
        &self.known
    }

    pub fn get(&self, id: Uuid) -> Result<&Network, NetworksError> {
        let network = self.known.iter().find(|network| network.id == id);
        network.ok_or(NetworksError::Gone)
    }

    pub fn add(&mut self, mut network: Network) -> Result<Network, NetworksError> {
        network.name = checked(&network.name)?;
        if let Some(known) = self.with_origin(&network.origin) {
            return Err(NetworksError::KnownAlready(known.name.clone()));
        }
        let mut changed = self.known.clone();
        changed.push(network.clone());
        self.save(changed)?;
        Ok(network)
    }

    pub fn with_origin(&self, origin: &Origin) -> Option<&Network> {
        self.known.iter().find(|network| network.origin == *origin)
    }

    pub fn rename(&mut self, id: Uuid, name: &str) -> Result<(), NetworksError> {
        let name = checked(name)?;
        let mut changed = self.known.clone();
        let network = changed.iter_mut().find(|network| network.id == id);
        network.ok_or(NetworksError::Gone)?.name = name;
        Ok(self.save(changed)?)
    }

    pub fn remove(&mut self, id: Uuid) -> Result<(), NetworksError> {
        let mut changed = self.known.clone();
        changed.retain(|network| network.id != id);
        Ok(self.save(changed)?)
    }

    /// A crash in the middle leaves the old list, never half of the new one.
    fn save(&mut self, changed: Vec<Network>) -> io::Result<()> {
        if let Some(folder) = self.file.parent() {
            fs::create_dir_all(folder)?;
        }
        let unfinished = beside(&self.file, "new");
        fs::write(&unfinished, serde_json::to_vec_pretty(&changed)?)?;
        fs::rename(&unfinished, &self.file)?;
        self.known = changed;
        Ok(())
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

fn beside(file: &Path, ending: &str) -> PathBuf {
    let mut name = file.as_os_str().to_owned();
    name.push(".");
    name.push(ending);
    name.into()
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
        networks.remove(one.id).expect("one less");

        let zwei = Network {
            name: "Zwei".to_owned(),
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
    fn a_list_nobody_understands_is_kept_aside() {
        let folder = TempDir::new().expect("a folder");
        let file = folder.path().join("networks.json");
        fs::write(&file, "[{").expect("a broken list");

        let networks = Networks::open(file.clone()).expect("an empty list");

        assert!(networks.all().is_empty());
        let aside = fs::read_to_string(beside(&file, "broken")).expect("the old list");
        assert_eq!(aside, "[{");
    }
}

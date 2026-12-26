use std::{
    fs, io,
    path::{Path, PathBuf},
};

use serde::{Serialize, de::DeserializeOwned};
use tauri_plugin_log::log;

/// Something small that outlives the app in a file of its own.
pub struct Stored<T> {
    file: PathBuf,
    value: T,
}

impl<T: Default + DeserializeOwned + Serialize> Stored<T> {
    /// Reads the file. One that cannot be understood is set aside, so that nothing writes over it.
    pub fn open(file: PathBuf) -> io::Result<Self> {
        let value = match fs::read(&file) {
            Ok(bytes) => serde_json::from_slice(&bytes).or_else(|error| {
                log::error!("Could not understand {}: {error}", file.display());
                fs::rename(&file, beside(&file, "broken")).map(|()| T::default())
            })?,
            Err(error) if error.kind() == io::ErrorKind::NotFound => T::default(),
            Err(error) => return Err(error),
        };
        Ok(Self { file, value })
    }

    pub fn value(&self) -> &T {
        &self.value
    }

    /// A crash in the middle leaves the old file, never half of the new one.
    pub fn save(&mut self, changed: T) -> io::Result<()> {
        if let Some(folder) = self.file.parent() {
            fs::create_dir_all(folder)?;
        }
        let unfinished = beside(&self.file, "new");
        fs::write(&unfinished, serde_json::to_vec_pretty(&changed)?)?;
        fs::rename(&unfinished, &self.file)?;
        self.value = changed;
        Ok(())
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

    #[test]
    fn what_was_saved_is_there_again() {
        let folder = TempDir::new().expect("a folder");
        let file = folder.path().join("config").join("numbers.json");
        let mut stored = Stored::open(file.clone()).expect("no file yet");
        assert_eq!(stored.value(), &Vec::<u8>::new());

        stored.save(vec![1, 2]).expect("a file");

        assert_eq!(stored.value(), &[1, 2]);
        let again = Stored::<Vec<u8>>::open(file).expect("the file");
        assert_eq!(again.value(), &[1, 2]);
    }

    #[test]
    fn a_file_nobody_understands_is_kept_aside() {
        let folder = TempDir::new().expect("a folder");
        let file = folder.path().join("numbers.json");
        fs::write(&file, "[1").expect("a broken file");

        let stored = Stored::<Vec<u8>>::open(file.clone()).expect("an empty start");

        assert!(stored.value().is_empty());
        let aside = fs::read_to_string(beside(&file, "broken")).expect("the old file");
        assert_eq!(aside, "[1");
    }
}

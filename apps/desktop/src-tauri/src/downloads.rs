use std::path::{Path, PathBuf};

/// Where a file of this name goes in [folder] without writing over another: "lobby (1).tar.gz" beside "lobby.tar.gz".
pub fn free_place(folder: &Path, name: &str, taken: impl Fn(&Path) -> bool) -> PathBuf {
    let first = folder.join(name);
    if !taken(&first) {
        return first;
    }
    // A dot in front hides a file and starts no ending.
    let ending = name
        .char_indices()
        .skip(1)
        .find_map(|(at, letter)| (letter == '.').then_some(at))
        .unwrap_or(name.len());
    let (stem, ending) = name.split_at(ending);
    (1..)
        .map(|number| folder.join(format!("{stem} ({number}){ending}")))
        .find(|place| !taken(place))
        .unwrap_or(first)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn no_download_writes_over_another() {
        let folder = Path::new("Downloads");
        let place = |name: &str, there: &[&str]| {
            free_place(folder, name, |place| {
                there.iter().any(|name| place == folder.join(name))
            })
        };
        assert_eq!(place("a.zip", &[]), folder.join("a.zip"));
        assert_eq!(place("a.zip", &["a.zip"]), folder.join("a (1).zip"));
        assert_eq!(
            place("lobby.tar.gz", &["lobby.tar.gz", "lobby (1).tar.gz"]),
            folder.join("lobby (2).tar.gz")
        );
        assert_eq!(place(".env", &[".env"]), folder.join(".env (1)"));
        assert_eq!(place("notes", &["notes"]), folder.join("notes (1)"));
    }
}

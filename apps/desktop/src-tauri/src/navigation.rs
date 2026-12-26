//! Where the pages in a network's window may lead.

use url::Url;

use crate::origin::Origin;

/// Adding a passkey needs a browser that knows this computer's passkeys, which an app's own web view does not.
const ADD_PASSKEY: &str = "/login/passkeys/new";

#[derive(Debug, Eq, PartialEq)]
pub enum Way {
    /// The window goes there.
    Here,
    /// The system's browser, or its mail program, goes there.
    Outside,
    Nowhere,
}

/// Where an address leads that the page of a network goes to.
pub fn way(network: &Origin, url: &Url) -> Way {
    if network.holds(url) && url.path() != ADD_PASSKEY {
        return Way::Here;
    }
    match url.scheme() {
        // The empty pages of frames, which macOS asks about too.
        "about" => Way::Here,
        _ => way_out(url),
    }
}

/// Where an address leads that no window of ours shows.
pub fn way_out(url: &Url) -> Way {
    match url.scheme() {
        "https" | "http" | "mailto" => Way::Outside,
        _ => Way::Nowhere,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_window_stays_with_its_network() {
        let network = Origin::parse("dash.example.com").expect("an address");
        for (url, expected) in [
            ("https://dash.example.com/", Way::Here),
            (
                "https://dash.example.com/groups/lobby?section=templates",
                Way::Here,
            ),
            // A network whose dashboard knows no app yet signs in inside the window.
            ("https://dash.example.com/login?continue", Way::Here),
            ("https://dash.example.com/login/passkeys/new", Way::Outside),
            // A file the page made.
            ("blob:https://dash.example.com/0b1c", Way::Here),
            ("blob:https://evil.example/0b1c", Way::Nowhere),
            ("about:blank", Way::Here),
            ("about:srcdoc", Way::Here),
            ("https://modrinth.com/modpack/x", Way::Outside),
            ("https://dash.example.com.evil.example/", Way::Outside),
            ("http://dash.example.com/", Way::Outside),
            ("mailto:somebody@example.com", Way::Outside),
            ("file:///etc/passwd", Way::Nowhere),
            ("tauri://localhost/", Way::Nowhere),
            ("vscode://open", Way::Nowhere),
        ] {
            let address = Url::parse(url).expect("a url");
            assert_eq!(way(&network, &address), expected, "{url}");
        }
    }
}

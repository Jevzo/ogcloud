use std::{collections::HashMap, ops::Range, sync::Mutex, time::Duration};

use tokio::time::Instant;

use crate::{hub::lock, quit::Ending};

/// Sooner, it is the second click of a double click; later, somebody may have stayed and gone on with their work.
const INSISTED: Range<Duration> = Duration::from_secs(1)..Duration::from_secs(10);

/// What a page can hold up.
#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq)]
pub enum Deed {
    /// The end of its own window.
    Close,
    End(Ending),
}

/// Windows whose pages kept them open to ask somebody. A page can do that only once: whoever does the same again means
/// it, so no page keeps the app open for ever.
#[derive(Default)]
pub struct Held(Mutex<HashMap<(String, Deed), Instant>>);

impl Held {
    pub fn hold(&self, window: &str, deed: Deed, now: Instant) {
        let mut held = lock(&self.0);
        let since = held.entry((window.to_owned(), deed)).or_insert(now);
        if now - *since >= INSISTED.end {
            *since = now;
        }
    }

    pub fn is_insisted_on(&self, window: &str, deed: Deed, now: Instant) -> bool {
        lock(&self.0)
            .get(&(window.to_owned(), deed))
            .is_some_and(|since| INSISTED.contains(&(now - *since)))
    }

    /// For a window that is gone: the next one of its network starts over.
    pub fn forget(&self, window: &str) {
        lock(&self.0).retain(|(held, _), _| held != window);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const QUIT: Deed = Deed::End(Ending::Quit);

    #[test]
    fn only_a_second_thought_goes_through() {
        let held = Held::default();
        let start = Instant::now();
        let at = |millis| start + Duration::from_millis(millis);
        assert!(!held.is_insisted_on("one", QUIT, at(0)));
        held.hold("one", QUIT, at(0));
        assert!(!held.is_insisted_on("one", QUIT, at(300)));
        held.hold("one", QUIT, at(300));
        assert!(held.is_insisted_on("one", QUIT, at(1_000)));
        assert!(!held.is_insisted_on("two", QUIT, at(1_000)));
        assert!(!held.is_insisted_on("one", QUIT, at(10_000)));
        held.hold("one", QUIT, at(10_000));
        assert!(held.is_insisted_on("one", QUIT, at(12_000)));
    }

    #[test]
    fn whoever_stayed_on_a_page_has_not_agreed_to_anything_else() {
        let held = Held::default();
        let now = Instant::now();
        held.hold("one", Deed::Close, now);
        let soon = now + Duration::from_secs(4);
        assert!(held.is_insisted_on("one", Deed::Close, soon));
        assert!(!held.is_insisted_on("one", QUIT, soon));
        assert!(!held.is_insisted_on("one", Deed::End(Ending::Update), soon));
    }

    #[test]
    fn a_window_that_opens_again_starts_over() {
        let held = Held::default();
        let now = Instant::now();
        held.hold("one", Deed::Close, now);
        held.hold("two", Deed::Close, now);
        held.forget("one");
        let soon = now + Duration::from_secs(4);
        assert!(!held.is_insisted_on("one", Deed::Close, soon));
        assert!(held.is_insisted_on("two", Deed::Close, soon));
    }
}

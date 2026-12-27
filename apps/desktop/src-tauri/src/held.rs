use std::{collections::HashMap, ops::Range, sync::Mutex, time::Duration};

use tokio::time::Instant;

use crate::hub::lock;

/// Sooner, it is the second click of a double click; later, somebody may have stayed and gone on with their work.
const INSISTED: Range<Duration> = Duration::from_secs(1)..Duration::from_secs(10);

/// Windows whose pages kept them open to ask somebody. A page can do that only once: whoever closes its window again
/// means it, so no page keeps the app open for ever.
#[derive(Default)]
pub struct Held(Mutex<HashMap<String, Instant>>);

impl Held {
    pub fn hold(&self, window: &str, now: Instant) {
        let mut held = lock(&self.0);
        if held
            .get(window)
            .is_none_or(|since| now - *since >= INSISTED.end)
        {
            held.insert(window.to_owned(), now);
        }
    }

    pub fn is_insisted_on(&self, window: &str, now: Instant) -> bool {
        lock(&self.0)
            .get(window)
            .is_some_and(|since| INSISTED.contains(&(now - *since)))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_a_second_thought_goes_through() {
        let held = Held::default();
        let start = Instant::now();
        let at = |millis| start + Duration::from_millis(millis);
        assert!(!held.is_insisted_on("one", at(0)));
        held.hold("one", at(0));
        assert!(!held.is_insisted_on("one", at(300)));
        held.hold("one", at(300));
        assert!(held.is_insisted_on("one", at(1_000)));
        assert!(!held.is_insisted_on("two", at(1_000)));
        assert!(!held.is_insisted_on("one", at(10_000)));
        held.hold("one", at(10_000));
        assert!(held.is_insisted_on("one", at(12_000)));
    }
}

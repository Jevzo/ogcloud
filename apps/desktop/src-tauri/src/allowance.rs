use std::{
    collections::{HashMap, VecDeque},
    sync::Mutex,
    time::Duration,
};

use tokio::time::Instant;
use uuid::Uuid;

use crate::hub::lock;

/// What a network may do by itself that reaches out of its window. A browser too asks after the first few.
pub struct Allowances {
    /// Addresses in other programs, such as the system's browser.
    pub outside: Allowance,
    pub downloads: Allowance,
    /// Nobody reads more, and each notification on screen holds a thread. The rest shows in the network's window.
    pub notices: Allowance,
    /// Each says how many cases wait, so many reports at once need no more, and take no place from an alert.
    pub reports: Allowance,
}

impl Default for Allowances {
    fn default() -> Self {
        Self {
            outside: Allowance::new(5, Duration::from_secs(10)),
            downloads: Allowance::new(10, Duration::from_secs(10)),
            notices: Allowance::new(5, Duration::from_secs(60)),
            reports: Allowance::new(1, Duration::from_secs(60)),
        }
    }
}

/// So many of something for each network within a while.
pub struct Allowance {
    most: usize,
    within: Duration,
    taken: Mutex<HashMap<Uuid, VecDeque<Instant>>>,
}

impl Allowance {
    fn new(most: usize, within: Duration) -> Self {
        Self {
            most,
            within,
            taken: Mutex::default(),
        }
    }

    /// Takes one if there is one left.
    pub fn take(&self, network: Uuid, now: Instant) -> bool {
        let mut taken = lock(&self.taken);
        let taken = taken.entry(network).or_default();
        taken.retain(|taken| now - *taken < self.within);
        let left = taken.len() < self.most;
        if left {
            taken.push_back(now);
        }
        left
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_is_taken_comes_back_after_a_while() {
        let allowance = Allowance::new(2, Duration::from_secs(10));
        let start = Instant::now();
        let network = Uuid::from_u128(1);
        let takes = |seconds| allowance.take(network, start + Duration::from_secs(seconds));
        assert!(takes(0));
        assert!(takes(4));
        assert!(!takes(9));
        assert!(takes(10));
        assert!(!takes(13));
        assert!(takes(14));
    }

    #[test]
    fn no_network_uses_up_what_another_may() {
        let allowance = Allowance::new(1, Duration::from_secs(10));
        let now = Instant::now();
        assert!(allowance.take(Uuid::from_u128(1), now));
        assert!(!allowance.take(Uuid::from_u128(1), now));
        assert!(allowance.take(Uuid::from_u128(2), now));
    }
}

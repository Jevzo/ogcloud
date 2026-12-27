use std::{collections::HashSet, sync::Mutex};

use crate::hub::lock;

/// The windows that are being made. Tauri knows a window only afterwards, so two threads could make the same one.
#[derive(Default)]
pub struct Claims(Mutex<HashSet<String>>);

/// Ends when it is dropped.
pub struct Claim<'a> {
    claims: &'a Claims,
    label: String,
}

impl Claims {
    /// None while somebody else makes that window.
    pub fn take(&self, label: &str) -> Option<Claim<'_>> {
        lock(&self.0).insert(label.to_owned()).then(|| Claim {
            claims: self,
            label: label.to_owned(),
        })
    }
}

impl Drop for Claim<'_> {
    fn drop(&mut self) {
        lock(&self.claims.0).remove(&self.label);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn one_at_a_time_makes_a_window() {
        let claims = Claims::default();
        let claim = claims.take("networks");
        assert!(claim.is_some());
        assert!(claims.take("networks").is_none());
        assert!(claims.take("network-1").is_some());
        drop(claim);
        assert!(claims.take("networks").is_some());
    }
}

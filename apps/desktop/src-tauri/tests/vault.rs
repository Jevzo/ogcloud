//! The system's own password store.
#![allow(clippy::expect_used, reason = "a test that lacks its setup has failed")]

use ogcloud_desktop::auth::{SystemVault, Vault};
use uuid::Uuid;

#[test]
#[cfg_attr(
    target_os = "linux",
    ignore = "needs a secret service, which desktop.yml starts"
)]
fn a_token_stays_until_it_is_forgotten() {
    let vault = SystemVault::new("OgCloud test");
    let (network, other) = (Uuid::now_v7(), Uuid::now_v7());

    assert_eq!(vault.read(network).expect("nothing yet"), None);
    vault.write(network, "first").expect("a new entry");
    vault.write(network, "second").expect("a changed entry");
    let held = vault.read(network);
    let others = vault.read(other);
    vault.forget(network).expect("an entry to forget");

    assert_eq!(held.expect("an entry").as_deref(), Some("second"));
    assert_eq!(others.expect("another network's"), None);
    assert_eq!(vault.read(network).expect("nothing left"), None);
    vault.forget(network).expect("nothing left to forget");
}

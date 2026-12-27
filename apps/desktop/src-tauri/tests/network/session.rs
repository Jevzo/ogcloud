//! A network's login against a network that swaps refresh tokens as the API does (D-0090, D-0312).
#![allow(clippy::expect_used, reason = "a test that lacks its setup has failed")]

use std::{
    sync::{
        Arc,
        atomic::{AtomicU64, Ordering},
    },
    time::{Duration, UNIX_EPOCH},
};

use crate::support::{
    CODE, FakeNetwork, FakeVault, Fault, LIFETIME_SECONDS, answer_pages, browse, signs_in,
};
use ogcloud_desktop::auth::{AuthError, Session};
use tokio::sync::oneshot;
use uuid::Uuid;

const NETWORK: Uuid = Uuid::from_u128(1);
const RENEWAL: &str = "/oauth2/token refresh_token";
const EXCHANGE: &str = "/oauth2/token authorization_code";
const REVOCATION: &str = "/oauth2/revoke";

struct App {
    session: Arc<Session>,
    vault: Arc<FakeVault>,
    seconds: Arc<AtomicU64>,
}

impl App {
    fn new(network: &FakeNetwork, vault: Arc<FakeVault>) -> Self {
        let seconds = Arc::new(AtomicU64::new(1_000_000));
        let clock = {
            let seconds = Arc::clone(&seconds);
            Box::new(move || UNIX_EPOCH + Duration::from_secs(seconds.load(Ordering::SeqCst)))
        };
        let session = Session::new(NETWORK, network.origin(), vault.clone(), clock)
            .map(Arc::new)
            .expect("a session");
        Self {
            session,
            vault,
            seconds,
        }
    }

    /// An app whose login from before is good.
    fn signed_in(network: &FakeNetwork) -> Self {
        network.knows("before");
        Self::new(network, FakeVault::holding(NETWORK, "before"))
    }

    fn later(&self, seconds: u64) {
        self.seconds.fetch_add(seconds, Ordering::SeqCst);
    }
}

fn sign_in_required<T>(result: &Result<T, AuthError>) -> bool {
    matches!(result, Err(AuthError::SignInRequired(_)))
}

#[tokio::test]
async fn a_sign_in_comes_back_through_the_browser() {
    let network = FakeNetwork::start().await;
    let app = App::new(&network, Arc::default());
    assert!(sign_in_required(&app.session.access_token().await));

    let (signed_in, page) = signs_in(&app.session, &network, async || {
        browse(network.way_back(("code", CODE))).await
    })
    .await;

    signed_in.expect("a sign-in");
    assert_eq!(page, (200, "<p>welcome</p>".to_owned()));
    assert_eq!(
        app.session.access_token().await.expect("a token"),
        "access-1"
    );
    assert_eq!(app.vault.held(NETWORK).as_deref(), Some("refresh-1"));
    assert_eq!(network.asked(), [EXCHANGE]);
}

#[tokio::test]
async fn a_sign_in_that_is_turned_down_says_why() {
    let network = FakeNetwork::start().await;
    let app = App::new(&network, Arc::default());

    let (signed_in, page) = signs_in(&app.session, &network, async || {
        browse(network.way_back(("error", "access_denied"))).await
    })
    .await;

    let reason = signed_in.expect_err("no sign-in").to_string();
    assert!(reason.contains("access_denied"), "{reason}");
    assert_eq!(page, (200, "<p>sorry</p>".to_owned()));
    assert!(network.asked().is_empty());
}

/// A hostile network sends the browser on to an honest one, which answers the app's sign-in for it (D-0348).
#[tokio::test]
async fn no_network_gets_the_answer_of_another_one() {
    let network = FakeNetwork::start().await;
    let honest = FakeNetwork::start().await;
    let app = App::new(&network, Arc::default());

    for iss in [Some(honest.origin()), None] {
        let (signed_in, page) = signs_in(&app.session, &network, async || {
            let mut back = network.nameless_way_back(("code", CODE));
            if let Some(iss) = iss {
                back.query_pairs_mut()
                    .append_pair("iss", &String::from(iss));
            }
            browse(back).await
        })
        .await;

        assert!(sign_in_required(&signed_in), "{signed_in:?}");
        assert_eq!(page, (200, "<p>sorry</p>".to_owned()));
    }
    assert!(network.asked().is_empty());
}

#[tokio::test]
async fn whatever_else_asks_does_not_end_the_wait() {
    let network = FakeNetwork::start().await;
    let app = App::new(&network, Arc::default());

    let (signed_in, strangers) = signs_in(&app.session, &network, async || {
        let back = network.way_back(("code", CODE));
        let mut icon = back.clone();
        icon.set_path("/favicon.ico");
        let mut forged = back.clone();
        forged.set_query(Some("code=stolen&state=guessed"));
        let mut bare = back.clone();
        bare.set_query(None);
        let strangers = [
            browse(icon).await.0,
            browse(forged).await.0,
            browse(bare).await.0,
        ];
        browse(back).await;
        strangers
    })
    .await;

    signed_in.expect("a sign-in");
    assert_eq!(strangers, [404, 404, 404]);
}

#[tokio::test(start_paused = true)]
async fn nobody_waits_for_ever_for_a_closed_browser() {
    let network = FakeNetwork::start().await;
    let app = App::new(&network, Arc::default());

    let (signed_in, ()) = signs_in(&app.session, &network, async || {}).await;

    assert!(matches!(signed_in, Err(AuthError::TimedOut)));
}

#[tokio::test]
async fn a_newer_sign_in_ends_the_older_ones_wait() {
    let network = FakeNetwork::start().await;
    let app = App::new(&network, Arc::default());

    let (older, (newer, _)) = signs_in(&app.session, &network, async || {
        signs_in(&app.session, &network, async || {
            browse(network.way_back(("code", CODE))).await
        })
        .await
    })
    .await;

    assert!(matches!(older, Err(AuthError::Replaced)));
    newer.expect("a sign-in");
}

#[tokio::test]
async fn no_sign_in_outlives_a_sign_out() {
    no_sign_in_outlives(async |session| session.sign_out().await.expect("nothing to do yet")).await;
}

#[tokio::test]
async fn no_sign_in_outlives_its_network() {
    no_sign_in_outlives(async |session| session.discard().await).await;
}

async fn no_sign_in_outlives(end: impl AsyncFnOnce(&Session)) {
    let network = FakeNetwork::start().await;
    let app = App::new(&network, Arc::default());

    let (signed_in, ()) = signs_in(&app.session, &network, async || {
        end(&app.session).await;
        // Nobody may listen there any more.
        let _ = reqwest::get(network.way_back(("code", CODE))).await;
    })
    .await;

    assert!(matches!(signed_in, Err(AuthError::Replaced)));
    assert_eq!(app.vault.held(NETWORK), None);
    assert!(!network.has_login());
}

/// The browser is back already, but the sign-in still has to wait for a renewal.
#[tokio::test]
async fn a_sign_out_wins_over_a_code_that_nobody_used_yet() {
    let network = FakeNetwork::start().await;
    let app = App::signed_in(&network);
    let (arrived, arrives) = oneshot::channel();
    let (release, released) = oneshot::channel();
    network.next(Fault::Held(arrived, released));

    let (signed_in, ()) = signs_in(&app.session, &network, async || {
        let renewal = tokio::spawn({
            let session = Arc::clone(&app.session);
            async move { session.access_token().await }
        });
        arrives.await.expect("a renewal");
        browse(network.way_back(("code", CODE))).await;
        let (signed_out, ()) = tokio::join!(app.session.sign_out(), async {
            release.send(()).expect("a waiting renewal");
        });
        signed_out.expect("a sign-out");
        renewal.await.expect("a renewal").expect("a token");
    })
    .await;

    assert!(matches!(signed_in, Err(AuthError::Replaced)));
    assert!(!network.asked().contains(&EXCHANGE.to_owned()));
    assert_eq!(app.vault.held(NETWORK), None);
}

#[tokio::test]
async fn a_browser_that_does_not_open_is_named() {
    let network = FakeNetwork::start().await;
    let app = App::new(&network, Arc::default());

    let signed_in = app
        .session
        .sign_in(|_| Err("none found"), &answer_pages())
        .await;

    assert!(matches!(signed_in, Err(AuthError::NoBrowser(why)) if why == "none found"));
}

#[tokio::test]
async fn a_token_is_renewed_shortly_before_it_ends() {
    let network = FakeNetwork::start().await;
    let app = App::signed_in(&network);

    assert_eq!(app.session.access_token().await.expect("one"), "access-1");
    app.later(LIFETIME_SECONDS - 31);
    assert_eq!(app.session.access_token().await.expect("same"), "access-1");
    app.later(1);
    assert_eq!(app.session.access_token().await.expect("new"), "access-2");

    assert_eq!(app.vault.held(NETWORK).as_deref(), Some("refresh-2"));
    assert_eq!(network.asked(), [RENEWAL, RENEWAL]);
}

#[tokio::test]
async fn two_windows_share_one_renewal() {
    let network = FakeNetwork::start().await;
    let app = App::signed_in(&network);

    let (first, second) = tokio::join!(app.session.access_token(), app.session.access_token());

    assert_eq!(first.expect("a token"), "access-1");
    assert_eq!(second.expect("a token"), "access-1");
    assert_eq!(network.asked(), [RENEWAL]);
}

#[tokio::test]
async fn a_lost_answer_is_asked_for_again_at_once() {
    let network = FakeNetwork::start().await;
    let app = App::signed_in(&network);
    network.next(Fault::LostAnswer);

    assert_eq!(app.session.access_token().await.expect("one"), "access-2");
    assert_eq!(app.vault.held(NETWORK).as_deref(), Some("refresh-2"));
}

#[tokio::test]
async fn a_window_that_closes_takes_no_renewed_login_along() {
    let network = FakeNetwork::start().await;
    let app = App::signed_in(&network);
    let (arrived, arrival) = oneshot::channel();
    let (release, released) = oneshot::channel();
    network.next(Fault::Held(arrived, released));

    let window = {
        let session = Arc::clone(&app.session);
        tokio::spawn(async move { session.access_token().await })
    };
    arrival.await.expect("a renewal under way");
    window.abort();
    assert!(window.await.expect_err("a closed window").is_cancelled());
    release.send(()).expect("the network waits");

    assert_eq!(app.session.access_token().await.expect("one"), "access-1");
    assert_eq!(app.vault.held(NETWORK).as_deref(), Some("refresh-1"));
    assert_eq!(network.asked(), [RENEWAL]);
}

#[tokio::test]
async fn a_login_the_network_ended_is_gone_here_too() {
    let network = FakeNetwork::start().await;
    let app = App::signed_in(&network);
    network.ends_every_login();

    assert!(sign_in_required(&app.session.access_token().await));
    assert!(sign_in_required(&app.session.access_token().await));

    assert_eq!(app.vault.held(NETWORK), None);
    assert_eq!(network.asked(), [RENEWAL], "a dead token is presented once");
}

#[tokio::test]
async fn a_network_in_trouble_ends_no_login() {
    let network = FakeNetwork::start().await;
    let app = App::signed_in(&network);
    network.next(Fault::Status(429));
    network.next(Fault::Status(503));

    for status in [429, 503] {
        let failed = app.session.access_token().await;
        assert!(
            matches!(failed, Err(AuthError::Failed { status: answered, .. }) if answered == status),
            "{failed:?}"
        );
    }

    assert_eq!(app.session.access_token().await.expect("one"), "access-1");
}

#[tokio::test]
async fn a_network_that_is_away_ends_no_login() {
    let network = FakeNetwork::start().await;
    let app = App::signed_in(&network);
    network.stop().await;

    for failed in [
        app.session.access_token().await.map(drop),
        app.session.sign_out().await,
    ] {
        assert!(
            matches!(failed, Err(AuthError::Unreachable { .. })),
            "{failed:?}"
        );
    }
    assert_eq!(app.vault.held(NETWORK).as_deref(), Some("before"));
}

#[tokio::test]
async fn only_the_refused_token_is_forgotten() {
    let network = FakeNetwork::start().await;
    let app = App::signed_in(&network);
    app.session.access_token().await.expect("a token");

    app.session.forget_access_token(Some("an older one")).await;
    assert_eq!(app.session.access_token().await.expect("one"), "access-1");
    app.session.forget_access_token(Some("access-1")).await;
    assert_eq!(app.session.access_token().await.expect("one"), "access-2");
    app.session.forget_access_token(None).await;
    assert_eq!(app.session.access_token().await.expect("one"), "access-3");
}

#[tokio::test]
async fn signing_out_ends_the_login_at_the_network_too() {
    let network = FakeNetwork::start().await;
    let app = App::signed_in(&network);

    app.session.sign_out().await.expect("a sign-out");
    app.session.sign_out().await.expect("nothing left to do");

    assert!(!network.has_login());
    assert_eq!(app.vault.held(NETWORK), None);
    assert!(sign_in_required(&app.session.access_token().await));
    assert_eq!(network.asked(), [REVOCATION]);
}

#[tokio::test]
async fn a_locked_password_store_is_asked_again() {
    let network = FakeNetwork::start().await;
    let app = App::signed_in(&network);

    app.vault.is_broken(true);
    let locked = app.session.access_token().await;
    assert!(matches!(locked, Err(AuthError::Vault(_))), "{locked:?}");
    app.vault.is_broken(false);

    assert_eq!(app.session.access_token().await.expect("one"), "access-1");
}

#[tokio::test]
async fn a_login_no_store_takes_lasts_until_the_app_quits() {
    let network = FakeNetwork::start().await;
    let app = App::new(&network, Arc::default());
    app.vault.is_broken(true);

    let (signed_in, _) = signs_in(&app.session, &network, async || {
        browse(network.way_back(("code", CODE))).await
    })
    .await;
    signed_in.expect("a sign-in");
    app.later(LIFETIME_SECONDS);

    assert_eq!(app.session.access_token().await.expect("one"), "access-2");
    assert_eq!(app.vault.held(NETWORK), None);
}

//! A watcher against a network that counts its players and sends events.
#![allow(clippy::expect_used, reason = "a test that lacks its setup has failed")]

use std::{
    sync::Arc,
    time::{Duration, SystemTime},
};

use crate::support::{CASES, CODE, FakeNetwork, FakeVault, Fault, browse, signs_in};
use ogcloud_desktop::{
    api::Api,
    auth::Session,
    contract::AlertEvent,
    watch::{News, Pace, Standing, Summary, watch},
};
use serde_json::json;
use tokio::{
    sync::mpsc,
    task::JoinHandle,
    time::{self, timeout},
};
use uuid::Uuid;

const NETWORK: Uuid = Uuid::from_u128(1);
const OVERVIEW: &str = "/api/v1/overview";
/// Never reached by a test that passes.
const NEVER: Duration = Duration::from_secs(60 * 60);
const SOON: Duration = Duration::from_millis(5);

struct Watcher {
    session: Arc<Session>,
    news: mpsc::UnboundedReceiver<News>,
    task: JoinHandle<()>,
}

impl Watcher {
    fn new(network: &FakeNetwork, vault: Arc<FakeVault>, refresh: Duration) -> Self {
        let session = Session::new(NETWORK, network.origin(), vault, Box::new(SystemTime::now))
            .map(Arc::new)
            .expect("a session");
        let api = Api::new(network.origin(), Arc::clone(&session)).expect("an API");
        let pace = Pace {
            refresh,
            gather: SOON,
            first_pause: SOON,
            longest_pause: SOON,
            shortest_stream: NEVER,
        };
        let (sender, news) = mpsc::unbounded_channel();
        let task = tokio::spawn(watch(Arc::clone(&session), api, pace, move |heard| {
            // The test may be over already.
            let _ = sender.send(heard);
        }));
        Self {
            session,
            news,
            task,
        }
    }

    fn signed_in(network: &FakeNetwork) -> Self {
        network.knows("before");
        Self::new(network, FakeVault::holding(NETWORK, "before"), NEVER)
    }

    async fn hears(&mut self) -> News {
        timeout(Duration::from_secs(20), self.news.recv())
            .await
            .expect("some news in time")
            .expect("a watcher")
    }

    /// Skips what is told again, such as every try to reach a lost network.
    async fn hears_until(&mut self, wanted: &News) {
        while self.hears().await != *wanted {}
    }
}

impl Drop for Watcher {
    fn drop(&mut self) {
        self.task.abort();
    }
}

fn online(players: i32, problems: &[&str]) -> News {
    News::Standing(Standing::Online(Some(Summary {
        players,
        max_players: 1000,
        servers: 2,
        maintenance: false,
        problems: problems.iter().copied().map(str::to_owned).collect(),
    })))
}

/// A network whose watcher has already told of them.
async fn with_five_players() -> (FakeNetwork, Watcher) {
    let network = FakeNetwork::start().await;
    network.counts(5, &[]);
    let mut watcher = Watcher::signed_in(&network);
    assert_eq!(watcher.hears().await, online(5, &[]));
    (network, watcher)
}

#[tokio::test]
async fn events_bring_news_and_a_fresh_look() {
    let (network, mut watcher) = with_five_players().await;

    network.counts(6, &["NO_LEADER"]);
    for state in ["STARTING", "RUNNING"] {
        network.sends("server", &json!({ "state": state }));
    }
    assert_eq!(watcher.hears().await, online(6, &["NO_LEADER"]));

    network.sends("job", &json!({ "state": "RUNNING", "message": "1 of 2" }));
    network.sends(
        "job",
        &json!({ "state": "FAILED", "message": "lobby did not come back" }),
    );
    assert_eq!(
        watcher.hears().await,
        News::JobFailed("lobby did not come back".to_owned())
    );

    let alert = json!({
        "subjectId": "lobby",
        "severity": "CRITICAL",
        "kind": "group.crash-loop-paused",
        "attributes": { "a": "b" },
    });
    network.sends("alert", &alert);
    assert_eq!(
        watcher.hears().await,
        News::Alert(AlertEvent {
            subject_id: "lobby".to_owned(),
            kind: "group.crash-loop-paused".to_owned(),
            attributes: [("a".to_owned(), "b".to_owned())].into(),
        })
    );
    assert_eq!(watcher.hears().await, online(6, &["NO_LEADER"]));
}

#[tokio::test]
async fn cases_are_counted_first_and_with_each_change() {
    let network = FakeNetwork::start().await;
    network.has_cases(1);
    let mut watcher = Watcher::signed_in(&network);
    watcher.hears_until(&News::Cases(1)).await;

    network.has_cases(2);
    for _ in 0..3 {
        network.sends("case", &json!({ "caseId": NETWORK }));
    }
    watcher.hears_until(&News::Cases(2)).await;
}

#[tokio::test]
async fn cases_that_cannot_be_counted_lose_no_network() {
    let network = FakeNetwork::start().await;
    network.counts(5, &[]);
    network.has_cases(1);
    network.knows("before");
    let vault = FakeVault::holding(NETWORK, "before");
    let mut watcher = Watcher::new(&network, vault, SOON);
    watcher.hears_until(&News::Cases(1)).await;

    network.cannot_count_cases();
    network.sends("case", &json!({ "caseId": NETWORK }));
    let counted = || {
        network
            .asked()
            .iter()
            .filter(|asked| *asked == CASES)
            .count()
    };
    let before = counted();
    while counted() < before + 2 {
        assert_eq!(watcher.hears().await, online(5, &[]));
    }

    network.has_cases(3);
    watcher.hears_until(&News::Cases(3)).await;
}

#[tokio::test]
async fn the_counts_are_read_again_without_an_event() {
    let network = FakeNetwork::start().await;
    network.counts(5, &[]);
    network.knows("before");
    let vault = FakeVault::holding(NETWORK, "before");
    let mut watcher = Watcher::new(&network, vault, SOON);
    watcher.hears_until(&online(5, &[])).await;
    network.counts(7, &[]);
    watcher.hears_until(&online(7, &[])).await;
}

#[tokio::test]
async fn a_stream_that_ends_is_opened_again() {
    let (network, mut watcher) = with_five_players().await;
    network.counts(8, &[]);
    network.ends_stream();
    assert_eq!(watcher.hears().await, online(8, &[]));
}

/// As after the computer slept: the connection looks open, but nothing comes any more.
#[tokio::test]
async fn a_stream_that_falls_silent_is_opened_again() {
    let (network, mut watcher) = with_five_players().await;
    network.counts(8, &[]);
    time::pause();
    time::advance(Duration::from_secs(61)).await;
    time::resume();
    assert_eq!(watcher.hears().await, online(8, &[]));
}

#[tokio::test]
async fn a_lost_network_is_tried_until_it_answers() {
    let network = FakeNetwork::start().await;
    network.counts(5, &[]);
    for _ in 0..3 {
        network.next(Fault::Status(503));
    }
    let mut watcher = Watcher::signed_in(&network);
    for _ in 0..3 {
        assert_eq!(watcher.hears().await, News::Standing(Standing::Lost));
    }
    assert_eq!(watcher.hears().await, online(5, &[]));
}

#[tokio::test]
async fn somebody_who_may_not_read_the_overview_is_still_told_the_rest() {
    let network = FakeNetwork::start().await;
    let mut watcher = Watcher::signed_in(&network);
    assert_eq!(
        watcher.hears().await,
        News::Standing(Standing::Online(None))
    );
    network.sends("job", &json!({ "state": "FAILED", "message": "no" }));
    assert_eq!(watcher.hears().await, News::JobFailed("no".to_owned()));
}

#[tokio::test]
async fn an_ended_login_is_noticed_and_a_new_one_too() {
    let (network, mut watcher) = with_five_players().await;

    watcher.session.sign_out().await.expect("a sign-out");
    watcher
        .hears_until(&News::Standing(Standing::SignedOut))
        .await;
    let asked = network.asked().len();

    let (signed_in, _) = signs_in(&watcher.session, &network, async || {
        browse(network.way_back(("code", CODE))).await
    })
    .await;
    signed_in.expect("a sign-in");
    watcher.hears_until(&online(5, &[])).await;
    let since = network.asked().split_off(asked);
    assert_eq!(
        since.iter().filter(|asked| *asked == OVERVIEW).count(),
        1,
        "nothing is asked while nobody is signed in: {since:?}"
    );
}

#[tokio::test]
async fn a_token_refused_early_is_renewed() {
    let (network, mut watcher) = with_five_players().await;
    network.refuses_the_token();
    network.sends("server", &json!({}));
    assert_eq!(watcher.hears().await, online(5, &[]));
}

#[tokio::test]
async fn a_locked_password_store_is_asked_once() {
    let network = FakeNetwork::start().await;
    let vault = FakeVault::holding(NETWORK, "before");
    vault.is_broken(true);
    let mut watcher = Watcher::new(&network, vault, NEVER);
    assert_eq!(watcher.hears().await, News::Standing(Standing::SignedOut));
    assert!(
        timeout(SOON * 20, watcher.news.recv()).await.is_err(),
        "it was asked again"
    );
    assert_eq!(network.asked(), [""; 0]);
}

#[tokio::test]
async fn a_password_store_opened_later_ends_the_wait() {
    let network = FakeNetwork::start().await;
    network.counts(5, &[]);
    network.knows("before");
    let vault = FakeVault::holding(NETWORK, "before");
    vault.is_broken(true);
    let mut watcher = Watcher::new(&network, Arc::clone(&vault), NEVER);
    assert_eq!(watcher.hears().await, News::Standing(Standing::SignedOut));

    vault.is_broken(false);
    let window = watcher.session.access_token().await;

    window.expect("a token");
    watcher.hears_until(&online(5, &[])).await;
}

//! Keeps an eye on one network, whether or not a window shows it.

use std::{
    sync::{
        Arc,
        atomic::{AtomicBool, Ordering},
    },
    time::Duration,
};

use tauri_plugin_log::log;
use tokio::{
    sync::watch::Receiver,
    time::{Instant, sleep, sleep_until},
};

use crate::{
    api::Api,
    auth::{AuthError, Session},
    contract::{AlertEvent, OverviewView},
    events::Event,
};

const RUNNING: &str = "RUNNING";
const FAILED: &str = "FAILED";

/// How a network stands, as far as this computer can tell.
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub enum Standing {
    #[default]
    Connecting,
    SignedOut,
    /// Without a summary for somebody who may not read it.
    Online(Option<Summary>),
    Lost,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Summary {
    pub players: i32,
    pub max_players: i32,
    pub servers: i32,
    pub maintenance: bool,
    /// What keeps the platform itself from working (D-0336), by its kind.
    pub problems: Vec<String>,
}

impl From<OverviewView> for Summary {
    fn from(overview: OverviewView) -> Self {
        let running = overview.servers_by_state.get(RUNNING);
        Self {
            players: overview.players_online,
            max_players: overview.max_players,
            servers: running.copied().unwrap_or_default(),
            maintenance: overview.maintenance,
            problems: overview.problems.into_iter().map(|it| it.kind).collect(),
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub enum News {
    /// Also told again while nothing changes: a lost network with every try to reach it.
    Standing(Standing),
    Alert(AlertEvent),
    /// With what the job said last.
    JobFailed(String),
    /// How many cases wait for a moderator, for somebody who may know.
    Cases(i32),
}

/// How often a watcher looks and tries again.
pub struct Pace {
    /// Heartbeats change the counts without an event.
    pub refresh: Duration,
    /// A rollout sends many events a second; one look answers them all.
    pub gather: Duration,
    pub first_pause: Duration,
    pub longest_pause: Duration,
    /// A stream that ends sooner did not end as it should.
    pub shortest_stream: Duration,
}

impl Default for Pace {
    fn default() -> Self {
        Self {
            refresh: Duration::from_secs(30),
            gather: Duration::from_secs(1),
            first_pause: Duration::from_secs(1),
            longest_pause: Duration::from_secs(30),
            shortest_stream: Duration::from_secs(10),
        }
    }
}

/// Watches a network until it is dropped.
pub async fn watch(session: Arc<Session>, api: Api, pace: Pace, tell: impl Fn(News) + Send + Sync) {
    let mut logins = session.logins();
    let mut pause = pace.first_pause;
    // The log names the reason once, not with every try.
    let explained = AtomicBool::new(false);
    let tell = |news| {
        if matches!(news, News::Standing(Standing::Online(_))) {
            explained.store(false, Ordering::Relaxed);
        }
        tell(news);
    };
    loop {
        logins.mark_unchanged();
        let since = Instant::now();
        match visit(&api, &mut logins, &pace, &tell).await {
            Ok(()) => {}
            Err(error @ (AuthError::Unreachable { .. } | AuthError::Failed { .. })) => {
                if !explained.swap(true, Ordering::Relaxed) {
                    log::info!("{} does not answer: {error}", api.origin());
                }
                tell(News::Standing(Standing::Lost));
            }
            // Also when the password store stays locked: asking again would show the system's question again and again.
            Err(error) => {
                log::info!("{} is not watched: {error}", api.origin());
                tell(News::Standing(Standing::SignedOut));
                if logins.changed().await.is_err() {
                    return;
                }
            }
        }
        if since.elapsed() >= pace.shortest_stream {
            pause = pace.first_pause;
            continue;
        }
        tokio::select! {
            () = sleep(pause) => pause = (pause * 2).min(pace.longest_pause),
            _ = logins.changed() => pause = pace.first_pause,
        }
    }
}

/// Follows one event stream until it ends or the login changes.
async fn visit(
    api: &Api,
    logins: &mut Receiver<()>,
    pace: &Pace,
    tell: &(impl Fn(News) + Sync),
) -> Result<(), AuthError> {
    // The stream first, so nothing falls between it and the overview.
    let mut events = api.events().await?;
    let mut look = Instant::now();
    // None while no case has changed since they were counted.
    let mut count = Some(look);
    loop {
        tokio::select! {
            event = events.next() => match event {
                None => return Ok(()),
                Some(Event::Changed) => look = look.min(Instant::now() + pace.gather),
                Some(Event::Job(job)) if job.state == FAILED => tell(News::JobFailed(job.message)),
                Some(Event::Job(_)) => {}
                Some(Event::Alert(alert)) => {
                    look = look.min(Instant::now() + pace.gather);
                    tell(News::Alert(alert));
                }
                Some(Event::Case) => {
                    count = count.or_else(|| Some(Instant::now() + pace.gather));
                }
            },
            () = sleep_until(look) => {
                let summary = api.overview().await?.map(Summary::from);
                tell(News::Standing(Standing::Online(summary)));
                look = Instant::now() + pace.refresh;
            }
            () = sleep_until(count.unwrap_or(look)), if count.is_some() => {
                count = match api.waiting_cases().await {
                    Ok(waiting) => {
                        waiting.map(News::Cases).into_iter().for_each(tell);
                        None
                    }
                    // Whether the network is there is for the overview to say.
                    Err(error @ (AuthError::Unreachable { .. } | AuthError::Failed { .. })) => {
                        log::info!("the cases of {} are not known: {error}", api.origin());
                        Some(Instant::now() + pace.refresh)
                    }
                    Err(error) => return Err(error),
                };
            }
            _ = logins.changed() => return Ok(()),
        }
    }
}

use std::time::Duration;

use reqwest::{Client, ClientBuilder, Response, redirect::Policy};
use serde::de::DeserializeOwned;

use crate::origin::Origin;

/// Below the 30 seconds for which the API takes a refresh token again whose answer got lost (D-0312).
const PATIENCE: Duration = Duration::from_secs(20);
const CONNECT_PATIENCE: Duration = Duration::from_secs(5);
/// Pings find a connection dead that the computer slept through; its requests alone would go on using it for minutes.
const PING_EVERY: Duration = Duration::from_secs(10);
const PING_PATIENCE: Duration = Duration::from_secs(5);

/// The network ends a stream after 5 minutes at most (D-0330).
const LONGEST_STREAM: Duration = Duration::from_secs(10 * 60);
/// The network says something every 25 seconds, so a stream this quiet is dead.
const LONGEST_SILENCE: Duration = Duration::from_secs(60);

/// An overview with thousands of groups is smaller. All networks share the app's memory.
const LARGEST_ANSWER: usize = 4 * 1024 * 1024;

/// Why nothing came that the app could use.
#[derive(Debug, thiserror::Error)]
pub enum NoAnswer {
    #[error(transparent)]
    Broken(reqwest::Error),
    #[error("the answer does not end")]
    TooLong,
    #[error("the answer makes no sense")]
    Senseless(#[from] serde_json::Error),
}

impl NoAnswer {
    /// Whether the network cannot have heard of the request.
    pub fn never_arrived(&self) -> bool {
        matches!(self, Self::Broken(error) if error.is_connect())
    }
}

impl From<reqwest::Error> for NoAnswer {
    /// Without the address, which could carry a ticket into the log.
    fn from(error: reqwest::Error) -> Self {
        Self::Broken(error.without_url())
    }
}

/// How the app talks to one network.
pub fn client(origin: &Origin) -> Result<Client, reqwest::Error> {
    shared(origin).timeout(PATIENCE).build()
}

/// For answers that go on for minutes.
pub fn stream_client(origin: &Origin) -> Result<Client, reqwest::Error> {
    shared(origin)
        .timeout(LONGEST_STREAM)
        .read_timeout(LONGEST_SILENCE)
        .build()
}

fn shared(origin: &Origin) -> ClientBuilder {
    Client::builder()
        .connect_timeout(CONNECT_PATIENCE)
        .http2_keep_alive_interval(PING_EVERY)
        .http2_keep_alive_timeout(PING_PATIENCE)
        .http2_keep_alive_while_idle(true)
        .https_only(origin.is_secure())
        // Neither a token nor a window follows a redirect to somewhere else.
        .redirect(Policy::none())
}

/// Reads an answer that has to be small.
pub async fn read<T: DeserializeOwned>(mut answer: Response) -> Result<T, NoAnswer> {
    let mut body = Vec::new();
    while let Some(piece) = answer.chunk().await? {
        if body.len() + piece.len() > LARGEST_ANSWER {
            return Err(NoAnswer::TooLong);
        }
        body.extend_from_slice(&piece);
    }
    Ok(serde_json::from_slice(&body)?)
}

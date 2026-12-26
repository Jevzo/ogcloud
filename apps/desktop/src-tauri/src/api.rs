//! What the app itself asks of a network, beside the dashboard in its window.

use std::{collections::VecDeque, sync::Arc, time::Duration};

use reqwest::{Client, Method, Response, StatusCode};
use serde::de::DeserializeOwned;
use tauri_plugin_log::log;
use tokio::time::{Instant, timeout_at};

use crate::{
    auth::{AuthError, Session},
    contract::{OverviewView, Ticket},
    events::{Event, EventReader},
    http,
    origin::Origin,
};

const OVERVIEW: &str = "/api/v1/overview";
const TICKETS: &str = "/api/v1/events/tickets";
const EVENTS: &str = "/api/v1/events";

/// The network ends a stream after 5 minutes at most (D-0330).
const LONGEST_STREAM: Duration = Duration::from_secs(10 * 60);
/// The network says something every 25 seconds, so a stream this quiet is dead, as after the computer slept.
const LONGEST_SILENCE: Duration = Duration::from_secs(60);
const LARGEST_EVENT: usize = 1024 * 1024;

pub struct Api {
    http: Client,
    origin: Origin,
    session: Arc<Session>,
}

impl Api {
    pub fn new(origin: Origin, session: Arc<Session>) -> Result<Self, reqwest::Error> {
        let http = http::client(&origin)?;
        Ok(Self {
            http,
            origin,
            session,
        })
    }

    pub fn origin(&self) -> &Origin {
        &self.origin
    }

    /// How the network is doing; none for somebody who may not know.
    pub async fn overview(&self) -> Result<Option<OverviewView>, AuthError> {
        match self.ask(Method::GET, OVERVIEW).await {
            Err(AuthError::Failed {
                status: StatusCode::FORBIDDEN,
                ..
            }) => Ok(None),
            answered => read(OVERVIEW, answered?).await.map(Some),
        }
    }

    /// Opens the network's live updates, which carry what this login may see.
    pub async fn events(&self) -> Result<EventStream, AuthError> {
        let Ticket { ticket } = read(TICKETS, self.ask(Method::POST, TICKETS).await?).await?;
        let mut address = self.origin.at(EVENTS);
        address.query_pairs_mut().append_pair("ticket", &ticket);
        let request = self.http.get(address).timeout(LONGEST_STREAM);
        let answer = checked(EVENTS, request.send().await)?;
        Ok(EventStream {
            answer,
            reader: EventReader::default(),
            waiting: VecDeque::new(),
            silent_until: Instant::now() + LONGEST_SILENCE,
        })
    }

    async fn ask(&self, method: Method, path: &'static str) -> Result<Response, AuthError> {
        let token = self.session.access_token().await?;
        match self.send(method.clone(), path, &token).await {
            // Its login may have ended early; asking for a fresh one tells.
            Err(AuthError::Failed {
                status: StatusCode::UNAUTHORIZED,
                ..
            }) => {
                self.session.forget_access_token(Some(&token)).await;
                let token = self.session.access_token().await?;
                self.send(method, path, &token).await
            }
            answered => answered,
        }
    }

    async fn send(
        &self,
        method: Method,
        path: &'static str,
        token: &str,
    ) -> Result<Response, AuthError> {
        let request = self.http.request(method, self.origin.at(path));
        checked(path, request.bearer_auth(token).send().await)
    }
}

fn checked(
    path: &'static str,
    answer: Result<Response, reqwest::Error>,
) -> Result<Response, AuthError> {
    let answer = answer.map_err(|cause| unreachable(path, cause))?;
    match answer.status() {
        status if status.is_success() => Ok(answer),
        status => Err(AuthError::Failed { path, status }),
    }
}

async fn read<T: DeserializeOwned>(path: &'static str, answer: Response) -> Result<T, AuthError> {
    let read = answer.json().await;
    read.map_err(|cause| unreachable(path, cause))
}

/// The error's own address could carry a ticket into the log.
fn unreachable(path: &'static str, cause: reqwest::Error) -> AuthError {
    AuthError::Unreachable {
        path,
        cause: cause.without_url(),
    }
}

pub struct EventStream {
    answer: Response,
    reader: EventReader,
    waiting: VecDeque<Event>,
    silent_until: Instant,
}

impl EventStream {
    /// None once the stream is over, however it ended; opening the next one tells whether the network is still there.
    /// A caller may give up waiting and ask again without losing anything.
    pub async fn next(&mut self) -> Option<Event> {
        loop {
            if let Some(event) = self.waiting.pop_front() {
                return Some(event);
            }
            match timeout_at(self.silent_until, self.answer.chunk()).await {
                Ok(Ok(Some(piece))) => {
                    self.silent_until = Instant::now() + LONGEST_SILENCE;
                    self.waiting.extend(self.reader.read(&piece));
                }
                Ok(Ok(None)) => return None,
                Ok(Err(error)) => {
                    log::info!("An event stream broke off: {}", error.without_url());
                    return None;
                }
                Err(_) => {
                    log::info!("An event stream fell silent");
                    return None;
                }
            }
            if self.reader.held() > LARGEST_EVENT {
                log::warn!("An event stream sends an event without an end");
                return None;
            }
        }
    }
}

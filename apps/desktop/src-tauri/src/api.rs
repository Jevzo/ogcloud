//! What the app itself asks of a network, beside the dashboard in its window.

use std::{collections::VecDeque, sync::Arc};

use reqwest::{Client, Method, Response, StatusCode};
use serde::de::DeserializeOwned;
use tauri_plugin_log::log;

use crate::{
    auth::{AuthError, Session},
    contract::{CaseCounts, OverviewView, Ticket},
    events::{Event, EventReader},
    http::{self, NoAnswer},
    origin::Origin,
    refusal::explained,
};

const OVERVIEW: &str = "/api/v1/overview";
const TICKETS: &str = "/api/v1/events/tickets";
const EVENTS: &str = "/api/v1/events";
/// Nobody looks at the answer, so it must not count as somebody being there for the cases they work on.
const CASES: &str = "/api/v1/cases/counts?background=true";

const LARGEST_EVENT: usize = 1024 * 1024;

pub struct Api {
    http: Client,
    streams: Client,
    origin: Origin,
    session: Arc<Session>,
}

impl Api {
    pub fn new(origin: Origin, session: Arc<Session>) -> Result<Self, reqwest::Error> {
        Ok(Self {
            http: http::client(&origin)?,
            streams: http::stream_client(&origin)?,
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

    /// How many cases wait for a moderator; none for somebody who may not know, or from a network without cases.
    pub async fn waiting_cases(&self) -> Result<Option<i32>, AuthError> {
        match self.ask(Method::GET, CASES).await {
            Err(AuthError::Failed {
                status: StatusCode::FORBIDDEN | StatusCode::NOT_FOUND,
                ..
            }) => Ok(None),
            answered => {
                let CaseCounts { open } = read(CASES, answered?).await?;
                Ok(Some(open))
            }
        }
    }

    /// Opens the network's live updates, which carry what this login may see.
    pub async fn events(&self) -> Result<EventStream, AuthError> {
        let Ticket { ticket } = read(TICKETS, self.ask(Method::POST, TICKETS).await?).await?;
        let mut address = self.origin.at(EVENTS);
        address.query_pairs_mut().append_pair("ticket", &ticket);
        let answer = checked(EVENTS, self.streams.get(address).send().await)?;
        Ok(EventStream {
            answer,
            reader: EventReader::default(),
            waiting: VecDeque::new(),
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
    let answer = answer.map_err(|cause| AuthError::Unreachable {
        path,
        cause: cause.into(),
    })?;
    match answer.status() {
        status if status.is_success() => Ok(answer),
        status => Err(AuthError::Failed { path, status }),
    }
}

async fn read<T: DeserializeOwned>(path: &'static str, answer: Response) -> Result<T, AuthError> {
    let read = http::read(answer).await;
    read.map_err(|cause| AuthError::Unreachable { path, cause })
}

pub struct EventStream {
    answer: Response,
    reader: EventReader,
    waiting: VecDeque<Event>,
}

impl EventStream {
    /// None once the stream is over, however it ended; opening the next one tells whether the network is still there.
    /// A caller may give up waiting and ask again without losing anything.
    pub async fn next(&mut self) -> Option<Event> {
        loop {
            if let Some(event) = self.waiting.pop_front() {
                return Some(event);
            }
            match self.answer.chunk().await {
                Ok(Some(piece)) => self.waiting.extend(self.reader.read(&piece)),
                Ok(None) => return None,
                Err(error) => {
                    let error = explained(&NoAnswer::from(error));
                    log::info!("An event stream broke off: {error}");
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

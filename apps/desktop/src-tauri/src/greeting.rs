//! What an address answers before anybody signs in.

use reqwest::StatusCode;
use serde::Deserialize;

use crate::{
    http::{self, NoAnswer},
    origin::Origin,
};

/// Open to everybody on every OgCloud, since a fresh install's first visitor needs it (D-0094).
const SETUP: &str = "/api/v1/setup";
const DASHBOARD: &str = "/";

#[derive(Debug, thiserror::Error)]
pub enum GreetingError {
    #[error("{path} gave no answer")]
    Unreachable {
        path: &'static str,
        #[source]
        cause: NoAnswer,
    },
    #[error("{path} answered {status}")]
    Failed {
        path: &'static str,
        status: StatusCode,
    },
    #[error("something else than OgCloud answers there")]
    SomethingElse,
}

#[derive(Deserialize)]
struct SetupStatus {
    #[serde(rename = "pending")]
    _pending: bool,
}

/// Whether an OgCloud network answers at an address somebody typed.
pub async fn is_ogcloud(origin: &Origin) -> Result<(), GreetingError> {
    let answer = get(origin, SETUP).await?;
    match answer.status() {
        status if status.is_server_error() => Err(GreetingError::Failed {
            path: SETUP,
            status,
        }),
        status if status.is_success() => match http::read::<SetupStatus>(answer).await {
            Ok(_) => Ok(()),
            Err(_) => Err(GreetingError::SomethingElse),
        },
        _ => Err(GreetingError::SomethingElse),
    }
}

/// Whether the dashboard's page comes, since a window that loads nothing says nothing.
pub async fn has_dashboard(origin: &Origin) -> Result<(), GreetingError> {
    let status = get(origin, DASHBOARD).await?.status();
    if status.is_success() {
        return Ok(());
    }
    Err(GreetingError::Failed {
        path: DASHBOARD,
        status,
    })
}

async fn get(origin: &Origin, path: &'static str) -> Result<reqwest::Response, GreetingError> {
    let unreachable = |cause: reqwest::Error| GreetingError::Unreachable {
        path,
        cause: cause.into(),
    };
    let client = http::client(origin).map_err(unreachable)?;
    client
        .get(origin.at(path))
        .send()
        .await
        .map_err(unreachable)
}

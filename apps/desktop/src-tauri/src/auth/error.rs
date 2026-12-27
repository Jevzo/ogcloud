use reqwest::StatusCode;

use super::VaultError;
use crate::http::NoAnswer;

/// Why a network gave no access token, or a sign-in or sign-out did not go through.
#[derive(Debug, thiserror::Error)]
pub enum AuthError {
    /// Only somebody signing in helps.
    #[error("nobody is signed in: {0}")]
    SignInRequired(String),
    #[error("{path} gave no answer")]
    Unreachable {
        path: &'static str,
        #[source]
        cause: NoAnswer,
    },
    /// Something other than tokens or a refusal, such as 429 from the rate limit.
    #[error("{path} answered {status}")]
    Failed {
        path: &'static str,
        status: StatusCode,
    },
    #[error("could not wait for the browser's answer")]
    Listening(#[from] std::io::Error),
    #[error("the browser did not come back in time")]
    TimedOut,
    #[error("a newer sign-in took over")]
    Replaced,
    #[error("could not open the browser: {0}")]
    NoBrowser(String),
    #[error("the system has no random numbers")]
    NoRandomness(#[from] getrandom::Error),
    #[error(transparent)]
    Vault(#[from] VaultError),
    /// A task of ours panicked or the app is quitting.
    #[error("the renewal was cut off")]
    CutOff(#[from] tokio::task::JoinError),
}

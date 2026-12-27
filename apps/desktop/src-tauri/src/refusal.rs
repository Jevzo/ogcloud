use std::{error::Error, io};

use reqwest::StatusCode;
use serde::Serialize;

use crate::{
    auth::AuthError, greeting::GreetingError, networks::NetworksError, origin::OriginError,
};

/// Why a command did not do what a page asked, in a form the page can put into words of its own. For the dashboard it
/// is `DesktopRefusal` in packages/auth.
#[derive(Debug, Serialize)]
pub struct Refusal {
    kind: Kind,
    /// For the log and for kinds the page does not know.
    message: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    path: Option<&'static str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    status: Option<u16>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
enum Kind {
    SignInRequired,
    Unreachable,
    Failed,
    TimedOut,
    Replaced,
    NoBrowser,
    PasswordStore,
    NoAddress,
    NotSecure,
    SomethingElse,
    NameMissing,
    NameTooLong,
    KnownAlready,
    Gone,
    Other,
}

impl Refusal {
    fn new(kind: Kind, error: &dyn Error) -> Self {
        Self {
            kind,
            message: explained(error),
            path: None,
            status: None,
        }
    }

    fn at(self, path: &'static str, status: Option<StatusCode>) -> Self {
        Self {
            path: Some(path),
            status: status.map(|status| status.as_u16()),
            ..self
        }
    }
}

/// An error with everything that caused it.
pub fn explained(error: &dyn Error) -> String {
    let mut message = error.to_string();
    let mut cause = error.source();
    while let Some(deeper) = cause {
        message = format!("{message}: {deeper}");
        cause = deeper.source();
    }
    message
}

impl From<AuthError> for Refusal {
    fn from(error: AuthError) -> Self {
        let refusal = |kind| Self::new(kind, &error);
        match error {
            AuthError::SignInRequired(_) => refusal(Kind::SignInRequired),
            AuthError::Unreachable { path, .. } => refusal(Kind::Unreachable).at(path, None),
            AuthError::Failed { path, status } => refusal(Kind::Failed).at(path, Some(status)),
            AuthError::TimedOut => refusal(Kind::TimedOut),
            AuthError::Replaced => refusal(Kind::Replaced),
            AuthError::NoBrowser(_) => refusal(Kind::NoBrowser),
            AuthError::Vault(_) => refusal(Kind::PasswordStore),
            AuthError::Listening(_) | AuthError::NoRandomness(_) | AuthError::CutOff(_) => {
                refusal(Kind::Other)
            }
        }
    }
}

impl From<GreetingError> for Refusal {
    fn from(error: GreetingError) -> Self {
        let refusal = |kind| Self::new(kind, &error);
        match error {
            GreetingError::Unreachable { path, .. } => refusal(Kind::Unreachable).at(path, None),
            GreetingError::Failed { path, status } => refusal(Kind::Failed).at(path, Some(status)),
            GreetingError::SomethingElse => refusal(Kind::SomethingElse),
        }
    }
}

impl From<OriginError> for Refusal {
    fn from(error: OriginError) -> Self {
        let kind = match error {
            OriginError::NoAddress => Kind::NoAddress,
            OriginError::NotSecure => Kind::NotSecure,
        };
        Self::new(kind, &error)
    }
}

impl From<NetworksError> for Refusal {
    fn from(error: NetworksError) -> Self {
        let kind = match error {
            NetworksError::NameMissing => Kind::NameMissing,
            NetworksError::NameTooLong => Kind::NameTooLong,
            NetworksError::KnownAlready(_) => Kind::KnownAlready,
            NetworksError::Gone => Kind::Gone,
            NetworksError::Unsaved(_) => Kind::Other,
        };
        Self::new(kind, &error)
    }
}

/// Errors a page can only show as they are.
macro_rules! others {
    ($($error:ty),+ $(,)?) => {$(
        impl From<$error> for Refusal {
            fn from(error: $error) -> Self {
                Self::new(Kind::Other, &error)
            }
        }
    )+};
}

others!(
    io::Error,
    reqwest::Error,
    tauri::Error,
    tauri_plugin_autostart::Error,
    tauri_plugin_opener::Error,
);

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    #[test]
    fn a_page_gets_what_its_words_depend_on() {
        let failed = AuthError::Failed {
            path: "/oauth2/token",
            status: StatusCode::TOO_MANY_REQUESTS,
        };
        assert_eq!(
            json!(Refusal::from(failed)),
            json!({
                "kind": "failed",
                "message": "/oauth2/token answered 429 Too Many Requests",
                "path": "/oauth2/token",
                "status": 429,
            })
        );
    }

    #[test]
    fn the_message_names_the_causes_too() {
        let unsaved = NetworksError::Unsaved(io::Error::other("the disk is full"));
        assert_eq!(
            json!(Refusal::from(unsaved)),
            json!({
                "kind": "other",
                "message": "the list of networks could not be saved: the disk is full",
            })
        );
    }
}

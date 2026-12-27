use std::time::Duration;

use reqwest::{Client, StatusCode};
use serde::Deserialize;
use url::Url;

use super::{AuthError, pkce::Challenge};
use crate::{http, origin::Origin};

/// The app's OAuth client, which every network's API registers itself.
const CLIENT: &str = "ogcloud-desktop";
const AUTHORIZE: &str = "/oauth2/authorize";
const TOKEN: &str = "/oauth2/token";
const REVOKE: &str = "/oauth2/revoke";

/// A network's authorization server (D-0012).
pub struct Authority {
    http: Client,
    origin: Origin,
}

/// What a sign-in or a renewal brings.
pub struct Tokens {
    pub access: String,
    pub lifetime: Duration,
    pub refresh: String,
}

#[derive(Deserialize)]
struct TokenAnswer {
    access_token: String,
    expires_in: u64,
    refresh_token: String,
}

impl Authority {
    pub fn new(origin: Origin) -> Result<Self, reqwest::Error> {
        let http = http::client(&origin)?;
        Ok(Self { http, origin })
    }

    pub fn origin(&self) -> &Origin {
        &self.origin
    }

    /// Where the browser signs somebody in, to come back to [redirect].
    pub fn sign_in_url(&self, challenge: &Challenge, redirect: &Url) -> Url {
        let mut url = self.origin.at(AUTHORIZE);
        url.query_pairs_mut().extend_pairs([
            ("response_type", "code"),
            ("client_id", CLIENT),
            ("redirect_uri", redirect.as_str()),
            ("scope", "openid"),
            ("state", &challenge.state),
            ("code_challenge", &challenge.challenge),
            ("code_challenge_method", "S256"),
        ]);
        url
    }

    pub async fn exchange(
        &self,
        code: &str,
        challenge: &Challenge,
        redirect: &Url,
    ) -> Result<Tokens, AuthError> {
        self.tokens(&[
            ("grant_type", "authorization_code"),
            ("code", code),
            ("redirect_uri", redirect.as_str()),
            ("code_verifier", &challenge.verifier),
        ])
        .await
    }

    pub async fn renew(&self, refresh: &str) -> Result<Tokens, AuthError> {
        self.tokens(&[("grant_type", "refresh_token"), ("refresh_token", refresh)])
            .await
    }

    /// Ends the login the refresh token belongs to.
    pub async fn revoke(&self, refresh: &str) -> Result<(), AuthError> {
        self.post(
            REVOKE,
            &[("token", refresh), ("token_type_hint", "refresh_token")],
        )
        .await?;
        Ok(())
    }

    async fn tokens(&self, grant: &[(&str, &str)]) -> Result<Tokens, AuthError> {
        let answer: TokenAnswer = http::read(self.post(TOKEN, grant).await?)
            .await
            .map_err(|cause| AuthError::Unreachable { path: TOKEN, cause })?;
        Ok(Tokens {
            access: answer.access_token,
            lifetime: Duration::from_secs(answer.expires_in),
            refresh: answer.refresh_token,
        })
    }

    async fn post(
        &self,
        path: &'static str,
        fields: &[(&str, &str)],
    ) -> Result<reqwest::Response, AuthError> {
        let form: Vec<_> = [("client_id", CLIENT)].iter().chain(fields).collect();
        let answer = self
            .http
            .post(self.origin.at(path))
            .form(&form)
            .send()
            .await
            .map_err(|cause| AuthError::Unreachable {
                path,
                cause: cause.into(),
            })?;
        match answer.status() {
            // A refused grant (400) or client (401) ends the login (RFC 6749 §5.2).
            status @ (StatusCode::BAD_REQUEST | StatusCode::UNAUTHORIZED) => Err(
                AuthError::SignInRequired(format!("{path} refused with {status}")),
            ),
            status if status.is_success() => Ok(answer),
            status => Err(AuthError::Failed { path, status }),
        }
    }
}

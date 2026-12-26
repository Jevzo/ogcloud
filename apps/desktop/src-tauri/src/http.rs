use std::time::Duration;

use reqwest::{Client, redirect::Policy};

use crate::origin::Origin;

/// Below the 30 seconds for which the API takes a refresh token again whose answer got lost (D-0312).
const PATIENCE: Duration = Duration::from_secs(20);
const CONNECT_PATIENCE: Duration = Duration::from_secs(5);

/// How the app talks to one network.
pub fn client(origin: &Origin) -> Result<Client, reqwest::Error> {
    Client::builder()
        .timeout(PATIENCE)
        .connect_timeout(CONNECT_PATIENCE)
        .https_only(origin.is_secure())
        // Neither a token nor a window follows a redirect to somewhere else.
        .redirect(Policy::none())
        .build()
}

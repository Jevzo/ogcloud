use std::{collections::HashMap, io, net::Ipv4Addr, time::Duration};

use tauri_plugin_log::log;
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpListener, TcpStream},
    task::JoinSet,
    time::timeout,
};
use url::Url;

use super::AuthError;
use crate::origin::Origin;

const PATH: &str = "/callback";
const LARGEST_REQUEST: usize = 16 * 1024;
/// Browsers also open connections on which they never ask for anything.
const REQUEST_PATIENCE: Duration = Duration::from_secs(10);

/// What the browser shows once a sign-in has come back, each a whole page.
pub struct AnswerPages {
    pub signed_in: String,
    pub turned_down: String,
}

/// Takes a sign-in's answer from the browser on this computer (RFC 8252, section 7.3).
pub struct Callback {
    listener: TcpListener,
    redirect: Url,
}

struct Request {
    stream: TcpStream,
    target: Url,
}

impl Callback {
    pub async fn listen() -> io::Result<Self> {
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).await?;
        let address = format!("http://{}{PATH}", listener.local_addr()?);
        let redirect = Url::parse(&address).map_err(io::Error::other)?;
        Ok(Self { listener, redirect })
    }

    pub fn redirect(&self) -> &Url {
        &self.redirect
    }

    /// The code [network] answers the sign-in that sent [state] with. Whatever else asks here is told that there is nothing.
    pub async fn code(
        self,
        network: &Origin,
        state: &str,
        pages: &AnswerPages,
    ) -> Result<String, AuthError> {
        let mut requests = JoinSet::new();
        loop {
            let request = tokio::select! {
                accepted = self.listener.accept() => {
                    let (stream, _) = accepted?;
                    let redirect = self.redirect.clone();
                    requests.spawn(timeout(REQUEST_PATIENCE, Request::read(stream, redirect)));
                    continue;
                }
                Some(read) = requests.join_next() => read,
            };
            // A connection that broke or stayed silent was no answer.
            let Ok(Ok(Ok(request))) = request else {
                continue;
            };
            let answer: HashMap<_, _> = request.target.query_pairs().into_owned().collect();
            if request.target.path() != PATH
                || answer.get("state").map(String::as_str) != Some(state)
            {
                request.answer("404 Not Found", "").await;
                continue;
            }
            // A hostile network can send the browser on to another one, whose code it must not get (RFC 9207, D-0348).
            let from = answer
                .get("iss")
                .map_or("a network without a name", String::as_str);
            if !Url::parse(from).is_ok_and(|from| network.holds(&from)) {
                request.answer("200 OK", &pages.turned_down).await;
                return Err(AuthError::SignInRequired(format!(
                    "the answer came from {from}, not from this network"
                )));
            }
            return match (answer.get("code"), answer.get("error")) {
                (Some(code), None) => {
                    request.answer("200 OK", &pages.signed_in).await;
                    Ok(code.clone())
                }
                (_, error) => {
                    request.answer("200 OK", &pages.turned_down).await;
                    let reason = error.map_or("no code came back", String::as_str);
                    Err(AuthError::SignInRequired(format!(
                        "the sign-in was turned down: {reason}"
                    )))
                }
            };
        }
    }
}

impl Request {
    async fn read(mut stream: TcpStream, base: Url) -> io::Result<Self> {
        let mut head = Vec::new();
        while !head.windows(4).any(|end| end == b"\r\n\r\n") {
            if head.len() > LARGEST_REQUEST || stream.read_buf(&mut head).await? == 0 {
                return Err(io::ErrorKind::InvalidData.into());
            }
        }
        let head = String::from_utf8_lossy(&head);
        let target = match head.split(' ').take(2).collect::<Vec<_>>()[..] {
            ["GET", target] => base.join(target).map_err(io::Error::other)?,
            _ => return Err(io::ErrorKind::InvalidData.into()),
        };
        Ok(Self { stream, target })
    }

    /// The sign-in does not depend on whether the browser still takes the page.
    async fn answer(mut self, status: &str, page: &str) {
        let head = format!(
            "HTTP/1.1 {status}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\n\
             Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'\r\n\
             Referrer-Policy: no-referrer\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n",
            page.len()
        );
        if let Err(error) = self.stream.write_all((head + page).as_bytes()).await {
            log::info!("The browser left before its page came: {error}");
        }
    }
}

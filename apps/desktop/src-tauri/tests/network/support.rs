//! A network that hands out tokens as OgCloud's API does, and a password store that can be broken.

use std::{
    collections::{HashMap, VecDeque},
    net::{Ipv4Addr, SocketAddr},
    sync::{
        Arc, Mutex, MutexGuard, PoisonError,
        atomic::{AtomicBool, Ordering},
    },
};

use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD};
use ogcloud_desktop::{
    auth::{Vault, VaultError},
    origin::Origin,
};
use sha2::{Digest, Sha256};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpListener, TcpStream},
    sync::oneshot,
    task::JoinHandle,
};
use url::{Url, form_urlencoded};
use uuid::Uuid;

pub const CODE: &str = "the-code";
/// How long this network's access tokens are good for.
pub const LIFETIME_SECONDS: u64 = 300;

type Fields = HashMap<String, String>;

/// What happens to the next request instead of a plain answer.
pub enum Fault {
    /// The network does what was asked, but its answer never arrives.
    LostAnswer,
    /// The network does nothing but answer with this.
    Status(u16),
    /// The answer waits for a word: the first end tells that the request is in, the second lets the answer go.
    Held(oneshot::Sender<()>, oneshot::Receiver<()>),
}

#[derive(Default)]
struct State {
    /// What the sign-in page was opened with.
    sign_in: Option<Fields>,
    /// The refresh token in use; the one before it is taken again, as within the API's 30 seconds (D-0312).
    refresh: Option<String>,
    swapped: Option<String>,
    issued: u32,
    faults: VecDeque<Fault>,
    asked: Vec<String>,
}

pub struct FakeNetwork {
    address: SocketAddr,
    state: Arc<Mutex<State>>,
    server: JoinHandle<()>,
}

impl FakeNetwork {
    pub async fn start() -> Self {
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0))
            .await
            .expect("a free port");
        let address = listener.local_addr().expect("an address");
        let state = Arc::new(Mutex::new(State::default()));
        let shared = Arc::clone(&state);
        let server = tokio::spawn(async move {
            while let Ok((stream, _)) = listener.accept().await {
                tokio::spawn(serve(stream, Arc::clone(&shared)));
            }
        });
        Self {
            address,
            state,
            server,
        }
    }

    pub fn origin(&self) -> Origin {
        Origin::parse(&format!("http://{}", self.address)).expect("an origin")
    }

    /// Somebody signed in before, with this refresh token.
    pub fn knows(&self, refresh: &str) {
        self.state().refresh = Some(refresh.to_owned());
    }

    pub fn ends_every_login(&self) {
        let mut state = self.state();
        state.refresh = None;
        state.swapped = None;
    }

    pub fn has_login(&self) -> bool {
        self.state().refresh.is_some()
    }

    pub fn next(&self, fault: Fault) {
        self.state().faults.push_back(fault);
    }

    /// Every request so far, each as its path and grant.
    pub fn asked(&self) -> Vec<String> {
        self.state().asked.clone()
    }

    /// Nobody answers at this address any more.
    pub async fn stop(self) {
        self.server.abort();
        // Its port is closed only once the task is really gone.
        assert!(self.server.await.is_err());
    }

    /// What the browser does with the sign-in page: shows it, and remembers what it was opened with.
    pub fn shows_page(&self, page: &Url) {
        assert_eq!(page.path(), "/oauth2/authorize");
        self.state().sign_in = Some(page.query_pairs().into_owned().collect());
    }

    /// The address the browser is sent back to, with this answer and the sign-in's own state.
    pub fn way_back(&self, answer: (&str, &str)) -> Url {
        let sign_in = self.state().sign_in.clone().expect("a sign-in page");
        let mut back = Url::parse(&sign_in["redirect_uri"]).expect("a redirect address");
        back.query_pairs_mut()
            .append_pair(answer.0, answer.1)
            .append_pair("state", &sign_in["state"]);
        back
    }

    fn state(&self) -> MutexGuard<'_, State> {
        lock(&self.state)
    }
}

fn lock<T>(shared: &Mutex<T>) -> MutexGuard<'_, T> {
    shared.lock().unwrap_or_else(PoisonError::into_inner)
}

impl State {
    fn answer(&mut self, path: &str, fields: &Fields) -> (u16, String) {
        // What everybody may ask, before any sign-in.
        match path {
            "/api/v1/setup" => return (200, r#"{"pending":false}"#.to_owned()),
            "/" => return (200, "<!doctype html>".to_owned()),
            _ => {}
        }
        assert_eq!(fields["client_id"], "ogcloud-desktop");
        match (path, fields.get("grant_type").map(String::as_str)) {
            ("/oauth2/token", Some("authorization_code")) => {
                let sign_in = self.sign_in.take().expect("one sign-in for one code");
                let challenge = URL_SAFE_NO_PAD.encode(Sha256::digest(&fields["code_verifier"]));
                let fits = fields["code"] == CODE
                    && fields["redirect_uri"] == sign_in["redirect_uri"]
                    && sign_in["code_challenge_method"] == "S256"
                    && sign_in["code_challenge"] == challenge;
                if fits { self.tokens() } else { refused() }
            }
            ("/oauth2/token", Some("refresh_token")) => {
                let presented = fields.get("refresh_token");
                if self.refresh.is_some()
                    && (presented == self.refresh.as_ref() || presented == self.swapped.as_ref())
                {
                    self.swapped = presented.cloned();
                    self.tokens()
                } else {
                    self.refresh = None;
                    refused()
                }
            }
            ("/oauth2/revoke", None) => {
                if fields.get("token") == self.refresh.as_ref() {
                    self.refresh = None;
                }
                (200, String::new())
            }
            _ => (404, String::new()),
        }
    }

    fn tokens(&mut self) -> (u16, String) {
        self.issued += 1;
        let number = self.issued;
        self.refresh = Some(format!("refresh-{number}"));
        let tokens = format!(
            r#"{{"access_token":"access-{number}","refresh_token":"refresh-{number}","token_type":"Bearer","expires_in":{LIFETIME_SECONDS}}}"#
        );
        (200, tokens)
    }
}

fn refused() -> (u16, String) {
    (400, r#"{"error":"invalid_grant"}"#.to_owned())
}

async fn serve(mut stream: TcpStream, shared: Arc<Mutex<State>>) {
    let (path, fields) = request(&mut stream).await;
    let fault = {
        let mut state = lock(&shared);
        let grant = fields.get("grant_type").map_or("", String::as_str);
        state
            .asked
            .push(format!("{path} {grant}").trim().to_owned());
        state.faults.pop_front()
    };
    let (status, body) = match fault {
        Some(Fault::Status(status)) => (status, String::new()),
        Some(Fault::LostAnswer) => {
            lock(&shared).answer(&path, &fields);
            return;
        }
        Some(Fault::Held(arrived, released)) => {
            arrived.send(()).expect("somebody waits for the request");
            released.await.expect("a word");
            lock(&shared).answer(&path, &fields)
        }
        None => lock(&shared).answer(&path, &fields),
    };
    let answer = format!(
        "HTTP/1.1 {status} X\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
        body.len()
    );
    stream
        .write_all(answer.as_bytes())
        .await
        .expect("the app reads its answer");
}

async fn request(stream: &mut TcpStream) -> (String, Fields) {
    let mut read = Vec::new();
    loop {
        stream.read_buf(&mut read).await.expect("a request");
        let text = String::from_utf8_lossy(&read);
        let Some((head, body)) = text.split_once("\r\n\r\n") else {
            continue;
        };
        let length = head
            .lines()
            .filter_map(|line| line.split_once(": "))
            .find(|(name, _)| name.eq_ignore_ascii_case("content-length"))
            .map_or(0, |(_, length)| length.parse().expect("a length"));
        if body.len() == length {
            let path = head.split(' ').nth(1).expect("a path").to_owned();
            let fields = form_urlencoded::parse(body.as_bytes()).into_owned();
            return (path, fields.collect());
        }
    }
}

/// Opens an address as a browser does and gives back the answer's status and page.
pub async fn browse(address: Url) -> (u16, String) {
    let answer = reqwest::get(address).await.expect("the app listens");
    let status = answer.status().as_u16();
    (status, answer.text().await.expect("a page"))
}

/// A password store in memory.
#[derive(Default)]
pub struct FakeVault {
    tokens: Mutex<HashMap<Uuid, String>>,
    broken: AtomicBool,
}

impl FakeVault {
    pub fn holding(network: Uuid, token: &str) -> Arc<Self> {
        let vault = Self::default();
        lock(&vault.tokens).insert(network, token.to_owned());
        Arc::new(vault)
    }

    pub fn held(&self, network: Uuid) -> Option<String> {
        lock(&self.tokens).get(&network).cloned()
    }

    pub fn is_broken(&self, broken: bool) {
        self.broken.store(broken, Ordering::SeqCst);
    }

    fn opened(&self) -> Result<MutexGuard<'_, HashMap<Uuid, String>>, VaultError> {
        if self.broken.load(Ordering::SeqCst) {
            return Err(VaultError("it is locked".to_owned()));
        }
        Ok(lock(&self.tokens))
    }
}

impl Vault for FakeVault {
    fn read(&self, network: Uuid) -> Result<Option<String>, VaultError> {
        Ok(self.opened()?.get(&network).cloned())
    }

    fn write(&self, network: Uuid, token: &str) -> Result<(), VaultError> {
        self.opened()?.insert(network, token.to_owned());
        Ok(())
    }

    fn forget(&self, network: Uuid) -> Result<(), VaultError> {
        self.opened()?.remove(&network);
        Ok(())
    }
}

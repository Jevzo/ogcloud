//! A network that hands out tokens as OgCloud's API does, and a password store that can be broken.

use std::{
    collections::{HashMap, VecDeque},
    convert::Infallible,
    net::{Ipv4Addr, SocketAddr},
    sync::{
        Arc, Mutex, MutexGuard, PoisonError,
        atomic::{AtomicBool, Ordering},
    },
};

use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD};
use ogcloud_desktop::{
    auth::{AnswerPages, AuthError, Session, Vault, VaultError},
    origin::Origin,
};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpListener, TcpStream},
    sync::{mpsc, oneshot},
    task::JoinHandle,
};
use url::{Url, form_urlencoded};
use uuid::Uuid;

pub const CODE: &str = "the-code";
const EVENTS: &str = "/api/v1/events?ticket=";
pub const CASES: &str = "/api/v1/cases/counts?background=true";
/// How long this network's access tokens are good for.
pub const LIFETIME_SECONDS: u64 = 300;

type Fields = HashMap<String, String>;

/// What happens to the next request instead of a plain answer.
pub enum Fault {
    /// The network does what was asked, but its answer never arrives.
    LostAnswer,
    /// The network does nothing but answer with this.
    Status(u16),
    /// The answer goes on for as long as somebody reads it.
    Endless,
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
    /// What the overview answers; without one, nobody may read it.
    overview: Option<String>,
    /// The answer to how many cases wait; without one, the network knows no cases.
    cases: Option<(u16, String)>,
    tickets: u32,
    /// The open event stream; dropping it ends the stream.
    stream: Option<mpsc::UnboundedSender<String>>,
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

    /// The access token that was good is not any more.
    pub fn refuses_the_token(&self) {
        self.state().issued += 1;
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

    pub fn counts(&self, players: i32, problems: &[&str]) {
        let problems: Vec<_> = problems
            .iter()
            .map(|kind| json!({ "kind": kind }))
            .collect();
        let overview = json!({
            "playersOnline": players,
            "maxPlayers": 1000,
            "maintenance": false,
            "serversByState": { "RUNNING": 2, "STARTING": 1 },
            "problems": problems,
            "somethingNewer": {},
        });
        self.state().overview = Some(overview.to_string());
    }

    pub fn has_cases(&self, waiting: i32) {
        self.state().cases = Some((200, json!({ "open": waiting }).to_string()));
    }

    pub fn cannot_count_cases(&self) {
        self.state().cases = Some((500, String::new()));
    }

    /// Sends an event to whoever has the stream open.
    pub fn sends(&self, name: &str, data: &Value) {
        let state = self.state();
        let stream = state.stream.as_ref().expect("an open stream");
        stream
            .send(format!("event:{name}\ndata:{data}\n\n"))
            .expect("a listener");
    }

    pub fn ends_stream(&self) {
        self.state().stream = None;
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

    /// The address the browser is sent back to, with this answer, the sign-in's own state and this network's name.
    pub fn way_back(&self, answer: (&str, &str)) -> Url {
        let mut back = self.nameless_way_back(answer);
        back.query_pairs_mut()
            .append_pair("iss", &String::from(self.origin()));
        back
    }

    /// The same without a word on which network it comes from.
    pub fn nameless_way_back(&self, answer: (&str, &str)) -> Url {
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
    fn answer(&mut self, request: &Request) -> (u16, String) {
        // What everybody may ask, before any sign-in.
        match request.path.as_str() {
            "/api/v1/setup" => return (200, r#"{"pending":false}"#.to_owned()),
            "/" => return (200, "<!doctype html>".to_owned()),
            path if path.starts_with("/api/") => return self.answer_somebody(request),
            _ => {}
        }
        let fields = &request.fields;
        assert_eq!(fields["client_id"], "ogcloud-desktop");
        match (
            request.path.as_str(),
            fields.get("grant_type").map(String::as_str),
        ) {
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

    fn answer_somebody(&mut self, request: &Request) -> (u16, String) {
        let good = self.refresh.is_some() && request.bearer == format!("access-{}", self.issued);
        if !good {
            return (401, String::new());
        }
        match (request.path.as_str(), &self.overview) {
            ("/api/v1/overview", Some(overview)) => (200, overview.clone()),
            ("/api/v1/overview", None) => (403, String::new()),
            (CASES, _) if let Some(answer) = &self.cases => answer.clone(),
            ("/api/v1/events/tickets", _) => {
                self.tickets += 1;
                (
                    200,
                    json!({ "ticket": format!("ticket {}", self.tickets) }).to_string(),
                )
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
    let request = request(&mut stream).await;
    let fault = {
        let mut state = lock(&shared);
        let grant = request.fields.get("grant_type").map_or("", String::as_str);
        state
            .asked
            .push(format!("{} {grant}", request.path).trim().to_owned());
        state.faults.pop_front()
    };
    if fault.is_none() && request.path.starts_with(EVENTS) {
        return serve_events(stream, &request.path, &shared).await;
    }
    let (status, body) = match fault {
        Some(Fault::Status(status)) => (status, String::new()),
        Some(Fault::LostAnswer) => {
            lock(&shared).answer(&request);
            return;
        }
        Some(Fault::Endless) => {
            let mut written = stream.write_all(b"HTTP/1.1 200 X\r\n\r\n\"").await;
            while written.is_ok() {
                written = stream.write_all(&[b'x'; 64 * 1024]).await;
            }
            return;
        }
        Some(Fault::Held(arrived, released)) => {
            arrived.send(()).expect("somebody waits for the request");
            released.await.expect("a word");
            lock(&shared).answer(&request)
        }
        None => lock(&shared).answer(&request),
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

/// Holds the stream open until the network ends it.
async fn serve_events(mut stream: TcpStream, path: &str, shared: &Mutex<State>) {
    let (sender, mut events) = mpsc::unbounded_channel();
    {
        let mut state = lock(shared);
        assert_eq!(path, format!("{EVENTS}ticket+{}", state.tickets));
        state.stream = Some(sender);
    }
    let head =
        "HTTP/1.1 200 X\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n:opened\n\n";
    let mut written = stream.write_all(head.as_bytes()).await;
    while let (Ok(()), Some(event)) = (&written, events.recv().await) {
        written = stream.write_all(event.as_bytes()).await;
    }
}

struct Request {
    path: String,
    bearer: String,
    fields: Fields,
}

async fn request(stream: &mut TcpStream) -> Request {
    let mut read = Vec::new();
    loop {
        stream.read_buf(&mut read).await.expect("a request");
        let text = String::from_utf8_lossy(&read);
        let Some((head, body)) = text.split_once("\r\n\r\n") else {
            continue;
        };
        let header = |wanted: &str| {
            head.lines()
                .filter_map(|line| line.split_once(": "))
                .find(|(name, _)| name.eq_ignore_ascii_case(wanted))
                .map_or("", |(_, value)| value)
        };
        let length = header("content-length").parse().unwrap_or(0);
        if body.len() == length {
            return Request {
                path: head.split(' ').nth(1).expect("a path").to_owned(),
                bearer: header("authorization").replace("Bearer ", ""),
                fields: form_urlencoded::parse(body.as_bytes())
                    .into_owned()
                    .collect(),
            };
        }
    }
}

/// Opens an address as a browser does and gives back the answer's status and page.
pub async fn browse(address: Url) -> (u16, String) {
    let answer = reqwest::get(address).await.expect("the app listens");
    let status = answer.status().as_u16();
    (status, answer.text().await.expect("a page"))
}

pub fn answer_pages() -> AnswerPages {
    AnswerPages {
        signed_in: "<p>welcome</p>".to_owned(),
        turned_down: "<p>sorry</p>".to_owned(),
    }
}

/// Signs in with a browser that shows the page, and then does what [browser] does.
pub async fn signs_in<T>(
    session: &Session,
    network: &FakeNetwork,
    browser: impl AsyncFnOnce() -> T,
) -> (Result<(), AuthError>, T) {
    let (opened, shown) = oneshot::channel();
    let open = |page: &Url| {
        network.shows_page(page);
        opened.send(()).expect("the browser waits");
        Ok::<_, Infallible>(())
    };
    let pages = answer_pages();
    tokio::join!(session.sign_in(open, &pages), async {
        shown.await.expect("a page");
        browser().await
    })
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

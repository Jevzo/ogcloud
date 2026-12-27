use std::{
    fmt::Display,
    sync::Arc,
    time::{Duration, SystemTime},
};

use tauri_plugin_log::log;
use tokio::{
    sync::{Mutex, watch},
    task::spawn_blocking,
    time::timeout,
};
use url::Url;
use uuid::Uuid;

use super::{
    AnswerPages, AuthError, Vault, VaultError,
    authority::{Authority, Tokens},
    callback::Callback,
    pkce::Challenge,
};
use crate::origin::Origin;

/// An access token is renewed when less than this is left, so no request leaves with one about to end.
const RENEW_BEFORE: Duration = Duration::from_secs(30);
/// Long enough to set up a second factor on the way.
const SIGN_IN_PATIENCE: Duration = Duration::from_secs(15 * 60);

/// Tells the time; the system's own, since a token also ages while the computer sleeps.
pub type Clock = Box<dyn Fn() -> SystemTime + Send + Sync>;

/// One network's login. Every window and the tray share it, so nobody presents a refresh token that was swapped already.
pub struct Session {
    network: Uuid,
    authority: Authority,
    vault: Arc<dyn Vault>,
    clock: Clock,
    login: Mutex<Login>,
    /// Counts whatever ends a sign-in that still waits for its browser.
    overtaking: watch::Sender<u64>,
    logins: watch::Sender<()>,
}

enum Login {
    /// The password store was not asked yet, or refused.
    Unread {
        refused: bool,
    },
    SignedOut,
    SignedIn {
        refresh: String,
        access: Option<Access>,
    },
}

struct Access {
    token: String,
    ends: SystemTime,
}

impl Session {
    pub fn new(
        network: Uuid,
        origin: Origin,
        vault: Arc<dyn Vault>,
        clock: Clock,
    ) -> Result<Self, reqwest::Error> {
        Ok(Self {
            network,
            authority: Authority::new(origin)?,
            vault,
            clock,
            login: Mutex::new(Login::Unread { refused: false }),
            overtaking: watch::Sender::default(),
            logins: watch::Sender::default(),
        })
    }

    /// Tells whenever somebody signed in or a login ended.
    pub fn logins(&self) -> watch::Receiver<()> {
        self.logins.subscribe()
    }

    /// Signs somebody in through the browser that [open] shows the page in. A second call and a sign-out end its wait.
    pub async fn sign_in<E: Display>(
        &self,
        open: impl FnOnce(&Url) -> Result<(), E>,
        pages: &AnswerPages,
    ) -> Result<(), AuthError> {
        let turn = self.overtake();
        let mut overtaking = self.overtaking.subscribe();
        let challenge = Challenge::new()?;
        let callback = Callback::listen().await?;
        let redirect = callback.redirect().clone();
        open(&self.authority.sign_in_url(&challenge, &redirect))
            .map_err(|error| AuthError::NoBrowser(error.to_string()))?;
        let answer = callback.code(self.authority.origin(), &challenge.state, pages);
        let code = tokio::select! {
            code = timeout(SIGN_IN_PATIENCE, answer) => {
                code.map_err(|_| AuthError::TimedOut)??
            }
            _ = overtaking.wait_for(|newest| *newest != turn) => return Err(AuthError::Replaced),
        };
        let mut login = self.login.lock().await;
        if *self.overtaking.borrow() != turn {
            return Err(AuthError::Replaced);
        }
        let tokens = self
            .authority
            .exchange(&code, &challenge, &redirect)
            .await?;
        self.keep(&mut login, tokens).await;
        self.logins.send_replace(());
        Ok(())
    }

    fn overtake(&self) -> u64 {
        let mut turn = 0;
        self.overtaking.send_modify(|newest| {
            *newest += 1;
            turn = *newest;
        });
        turn
    }

    /// An access token that is good for a while, renewed when it is about to end.
    pub async fn access_token(self: &Arc<Self>) -> Result<String, AuthError> {
        let session = Arc::clone(self);
        // A task of its own: a caller that goes away must not take the refresh token along that a renewal just brought.
        tokio::spawn(async move { session.good_token().await }).await?
    }

    /// Drops the access token, so that the next one carries the rights of now; a [refused] one only if it is still in use.
    pub async fn forget_access_token(&self, refused: Option<&str>) {
        if let Login::SignedIn { access, .. } = &mut *self.login.lock().await {
            access.take_if(|access| refused.is_none_or(|refused| refused == access.token));
        }
    }

    /// Ends the login at the network and here. When the network cannot be asked, the login stays, to try again.
    pub async fn sign_out(&self) -> Result<(), AuthError> {
        self.overtake();
        let mut login = self.login.lock().await;
        self.read(&mut login).await?;
        if let Login::SignedIn { refresh, .. } = &*login {
            match self.authority.revoke(refresh).await {
                // A login the network does not know any more has ended.
                Ok(()) | Err(AuthError::SignInRequired(_)) => {}
                Err(error) => return Err(error),
            }
        }
        self.drop_login(&mut login).await;
        Ok(())
    }

    /// Forgets the login here, for a network that cannot be told.
    pub async fn discard(&self) {
        self.overtake();
        self.drop_login(&mut *self.login.lock().await).await;
    }

    async fn good_token(&self) -> Result<String, AuthError> {
        let mut login = self.login.lock().await;
        self.read(&mut login).await?;
        let Login::SignedIn { refresh, access } = &*login else {
            return Err(AuthError::SignInRequired("there is no login".to_owned()));
        };
        if let Some(access) = access
            && access.ends > (self.clock)() + RENEW_BEFORE
        {
            return Ok(access.token.clone());
        }
        let renewed = match self.authority.renew(refresh).await {
            // The answer may have been lost, and the network takes the same token again only for a moment (D-0312).
            Err(AuthError::Unreachable { cause, .. }) if !cause.never_arrived() => {
                self.authority.renew(refresh).await
            }
            answered => answered,
        };
        match renewed {
            Ok(tokens) => Ok(self.keep(&mut login, tokens).await),
            Err(error) => {
                // A refused refresh token is dead for good: it ran out, was revoked or was used twice.
                if matches!(error, AuthError::SignInRequired(_)) {
                    self.drop_login(&mut login).await;
                }
                Err(error)
            }
        }
    }

    async fn read(&self, login: &mut Login) -> Result<(), AuthError> {
        if let Login::Unread { refused } = login {
            let network = self.network;
            let refused_before = std::mem::replace(refused, true);
            let stored = self.with_vault(move |vault| vault.read(network)).await?;
            *login = stored.map_or(Login::SignedOut, |refresh| Login::SignedIn {
                refresh,
                access: None,
            });
            if refused_before {
                // The watcher gave up on the locked store and waits for news of the login.
                self.logins.send_replace(());
            }
        }
        Ok(())
    }

    async fn keep(&self, login: &mut Login, tokens: Tokens) -> String {
        *login = Login::SignedIn {
            refresh: tokens.refresh.clone(),
            access: Some(Access {
                token: tokens.access.clone(),
                ends: (self.clock)() + tokens.lifetime,
            }),
        };
        let network = self.network;
        let stored = self.with_vault(move |vault| vault.write(network, &tokens.refresh));
        if let Err(error) = stored.await {
            log::warn!("This login lasts only until the app quits: {error}");
        }
        tokens.access
    }

    async fn drop_login(&self, login: &mut Login) {
        *login = Login::SignedOut;
        self.logins.send_replace(());
        let network = self.network;
        if let Err(error) = self.with_vault(move |vault| vault.forget(network)).await {
            log::warn!("An ended login stays in the password store: {error}");
        }
    }

    /// The system may ask somebody to unlock its store, which must not hold up the app.
    async fn with_vault<T: Send + 'static>(
        &self,
        work: impl FnOnce(&dyn Vault) -> Result<T, VaultError> + Send + 'static,
    ) -> Result<T, AuthError> {
        let vault = Arc::clone(&self.vault);
        Ok(spawn_blocking(move || work(&*vault)).await??)
    }
}

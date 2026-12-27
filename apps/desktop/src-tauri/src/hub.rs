use std::{
    collections::HashMap,
    sync::{Arc, Mutex, MutexGuard, PoisonError},
    time::SystemTime,
};

use uuid::Uuid;

use crate::{
    allowance::Allowances,
    auth::{AnswerPages, Session, Vault},
    claims::Claims,
    held::Held,
    lookout::Lookout,
    networks::{Network, Networks, NetworksError},
    quit::Ending,
    refusal::Refusal,
    settings::Settings,
    stored::Stored,
    texts::Texts,
    updates::Updates,
    watch::Standing,
};

/// What every window of the app and the tray share: the networks, and one login and one watcher for each.
pub struct Hub {
    networks: Mutex<Networks>,
    settings: Mutex<Stored<Settings>>,
    sessions: Mutex<HashMap<Uuid, Arc<Session>>>,
    /// The page a network's window goes to once its dashboard answers.
    destinations: Mutex<HashMap<Uuid, String>>,
    ending: Mutex<Option<Ending>>,
    vault: Arc<dyn Vault>,
    pub allowances: Allowances,
    pub claims: Claims,
    pub held: Held,
    pub lookout: Lookout,
    pub updates: Updates,
    pub texts: Texts,
    pub answers: AnswerPages,
}

impl Hub {
    pub fn new(
        networks: Networks,
        settings: Stored<Settings>,
        vault: Arc<dyn Vault>,
        texts: Texts,
    ) -> Self {
        Self {
            networks: Mutex::new(networks),
            settings: Mutex::new(settings),
            sessions: Mutex::default(),
            destinations: Mutex::default(),
            ending: Mutex::default(),
            vault,
            allowances: Allowances::default(),
            claims: Claims::default(),
            held: Held::default(),
            lookout: Lookout::default(),
            updates: Updates::default(),
            answers: texts.answer_pages(),
            texts,
        }
    }

    pub fn settings(&self) -> MutexGuard<'_, Stored<Settings>> {
        lock(&self.settings)
    }

    /// Every network with how it stands.
    pub fn standings(&self) -> Vec<(Network, Standing)> {
        let networks = self.networks().all().to_vec();
        let standing = |network: Network| (network.clone(), self.lookout.standing(network.id));
        networks.into_iter().map(standing).collect()
    }

    pub fn send_to(&self, network: Uuid, page: &str) {
        lock(&self.destinations).insert(network, page.to_owned());
    }

    pub fn take_destination(&self, network: Uuid) -> Option<String> {
        lock(&self.destinations).remove(&network)
    }

    /// Why the app ends as soon as the windows that ask somebody something are closed, if it does. Whatever else closes one
    /// calls that off.
    pub fn ending(&self) -> Option<Ending> {
        *lock(&self.ending)
    }

    pub fn set_ending(&self, ending: Option<Ending>) {
        *lock(&self.ending) = ending;
    }

    /// The list of networks, locked for as long as it is held.
    pub fn networks(&self) -> MutexGuard<'_, Networks> {
        lock(&self.networks)
    }

    pub fn network(&self, id: Uuid) -> Result<Network, NetworksError> {
        self.networks().get(id).cloned()
    }

    pub fn session(&self, id: Uuid) -> Result<Arc<Session>, Refusal> {
        let network = self.network(id)?;
        let mut sessions = lock(&self.sessions);
        if let Some(session) = sessions.get(&id) {
            return Ok(Arc::clone(session));
        }
        let vault = Arc::clone(&self.vault);
        let session = Session::new(id, network.origin, vault, Box::new(SystemTime::now))?;
        let session = Arc::new(session);
        sessions.insert(id, Arc::clone(&session));
        Ok(session)
    }

    pub fn remove(&self, id: Uuid) -> Result<(), NetworksError> {
        self.networks().remove(id)?;
        self.lookout.forget(id);
        self.take_destination(id);
        lock(&self.sessions).remove(&id);
        Ok(())
    }
}

/// Nothing here is left half done by a panic, so the next one may go on with it.
pub fn lock<T>(shared: &Mutex<T>) -> MutexGuard<'_, T> {
    shared.lock().unwrap_or_else(PoisonError::into_inner)
}

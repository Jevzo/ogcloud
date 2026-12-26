use std::{
    collections::HashMap,
    sync::{Arc, Mutex, MutexGuard, PoisonError},
    time::SystemTime,
};

use uuid::Uuid;

use crate::{
    auth::{AnswerPages, Session, Vault},
    networks::{Network, Networks, NetworksError},
    refusal::Refusal,
};

/// What every window of the app shares: the networks and one login for each.
pub struct Hub {
    networks: Mutex<Networks>,
    sessions: Mutex<HashMap<Uuid, Arc<Session>>>,
    vault: Arc<dyn Vault>,
    pub answers: AnswerPages,
}

impl Hub {
    pub fn new(networks: Networks, vault: Arc<dyn Vault>, answers: AnswerPages) -> Self {
        Self {
            networks: Mutex::new(networks),
            sessions: Mutex::default(),
            vault,
            answers,
        }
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
        lock(&self.sessions).remove(&id);
        Ok(())
    }
}

/// Nothing here is left half done by a panic, so the next one may go on with it.
fn lock<T>(shared: &Mutex<T>) -> MutexGuard<'_, T> {
    shared.lock().unwrap_or_else(PoisonError::into_inner)
}

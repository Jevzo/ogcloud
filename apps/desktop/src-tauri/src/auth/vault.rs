use keyring::Entry;
use uuid::Uuid;

/// Keeps each network's refresh token between two starts of the app.
pub trait Vault: Send + Sync {
    fn read(&self, network: Uuid) -> Result<Option<String>, VaultError>;
    fn write(&self, network: Uuid, token: &str) -> Result<(), VaultError>;
    fn forget(&self, network: Uuid) -> Result<(), VaultError>;
}

#[derive(Debug, thiserror::Error)]
#[error("the system's password store refused: {0}")]
pub struct VaultError(pub String);

impl From<keyring::Error> for VaultError {
    fn from(error: keyring::Error) -> Self {
        Self(error.to_string())
    }
}

/// The keychain on macOS, the credential manager on Windows and the secret service on Linux.
pub struct SystemVault {
    /// What the entries are listed under in the system's own tools.
    service: String,
}

impl SystemVault {
    pub fn new(service: impl Into<String>) -> Self {
        Self {
            service: service.into(),
        }
    }

    fn entry(&self, network: Uuid) -> Result<Entry, VaultError> {
        Ok(Entry::new(&self.service, &network.to_string())?)
    }
}

impl Vault for SystemVault {
    fn read(&self, network: Uuid) -> Result<Option<String>, VaultError> {
        match self.entry(network)?.get_password() {
            Err(keyring::Error::NoEntry) => Ok(None),
            other => Ok(Some(other?)),
        }
    }

    fn write(&self, network: Uuid, token: &str) -> Result<(), VaultError> {
        Ok(self.entry(network)?.set_password(token)?)
    }

    fn forget(&self, network: Uuid) -> Result<(), VaultError> {
        match self.entry(network)?.delete_credential() {
            Err(keyring::Error::NoEntry) => Ok(()),
            other => Ok(other?),
        }
    }
}

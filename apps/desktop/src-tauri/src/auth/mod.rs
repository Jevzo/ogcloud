//! A network's login: PKCE in the system's browser, access tokens in memory, the refresh token in the system's password
//! store. Pages only ever get access tokens (D-0316).

mod authority;
mod callback;
mod error;
mod pkce;
mod session;
mod vault;

pub use callback::AnswerPages;
pub use error::AuthError;
pub use session::{Clock, Session};
pub use vault::{SystemVault, Vault, VaultError};

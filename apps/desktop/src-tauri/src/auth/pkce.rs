use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD};
use sha2::{Digest, Sha256};

const VERIFIER_BYTES: usize = 32;
const STATE_BYTES: usize = 16;

/// One sign-in's PKCE pair (RFC 7636, S256) and its state.
pub struct Challenge {
    pub verifier: String,
    pub challenge: String,
    pub state: String,
}

impl Challenge {
    pub fn new() -> Result<Self, getrandom::Error> {
        let mut verifier = [0; VERIFIER_BYTES];
        let mut state = [0; STATE_BYTES];
        getrandom::fill(&mut verifier)?;
        getrandom::fill(&mut state)?;
        Ok(Self::of(verifier, state))
    }

    fn of(verifier: [u8; VERIFIER_BYTES], state: [u8; STATE_BYTES]) -> Self {
        let verifier = URL_SAFE_NO_PAD.encode(verifier);
        Self {
            challenge: URL_SAFE_NO_PAD.encode(Sha256::digest(&verifier)),
            verifier,
            state: URL_SAFE_NO_PAD.encode(state),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// RFC 7636, appendix B.
    #[test]
    fn the_challenge_is_the_verifiers_sha256() {
        let verifier = [
            116, 24, 223, 180, 151, 153, 224, 37, 79, 250, 96, 125, 216, 173, 187, 186, 22, 212,
            37, 77, 105, 214, 191, 240, 91, 88, 5, 88, 83, 132, 141, 121,
        ];
        let made = Challenge::of(verifier, [0; STATE_BYTES]);
        assert_eq!(made.verifier, "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk");
        assert_eq!(
            made.challenge,
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        );
    }

    #[test]
    fn every_sign_in_gets_its_own() {
        let first = Challenge::new().expect("random numbers");
        let second = Challenge::new().expect("random numbers");
        assert_ne!(first.verifier, second.verifier);
        assert_ne!(first.state, second.state);
    }
}

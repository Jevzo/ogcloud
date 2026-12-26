use std::fmt;

use url::{Host, Url};

/// A network's address: where its dashboard and its API answer (D-0098).
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Origin(Url);

/// Why an address names no network.
#[derive(Debug, Eq, PartialEq, thiserror::Error)]
pub enum OriginError {
    #[error("this is not an address")]
    NoAddress,
    #[error("a network's address starts with https://")]
    NotSecure,
    #[error("only the address itself, without a path or a user name")]
    NotOnlyOrigin,
}

impl Origin {
    /// Reads what somebody typed; without a scheme it means https. Plain http is for this computer only.
    pub fn parse(typed: &str) -> Result<Self, OriginError> {
        let typed = typed.trim();
        let full = if typed.contains("://") {
            typed.to_owned()
        } else {
            format!("https://{typed}")
        };
        let url = Url::parse(&full).map_err(|_| OriginError::NoAddress)?;
        let host = url.host().ok_or(OriginError::NoAddress)?;
        match url.scheme() {
            "https" => {}
            "http" if is_this_computer(&host) => {}
            _ => return Err(OriginError::NotSecure),
        }
        let bare = url.path() == "/"
            && url.query().is_none()
            && url.fragment().is_none()
            && url.username().is_empty()
            && url.password().is_none();
        if bare {
            Ok(Self(url))
        } else {
            Err(OriginError::NotOnlyOrigin)
        }
    }

    /// The address of [path] on this network; the path is one of ours, never something typed.
    pub fn at(&self, path: &str) -> Url {
        let mut url = self.0.clone();
        url.set_path(path);
        url
    }

    pub fn holds(&self, url: &Url) -> bool {
        self.0.origin() == url.origin()
    }

    pub fn is_secure(&self) -> bool {
        self.0.scheme() == "https"
    }
}

impl fmt::Display for Origin {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str(&self.0.origin().ascii_serialization())
    }
}

fn is_this_computer(host: &Host<&str>) -> bool {
    match host {
        Host::Domain(name) => *name == "localhost" || name.ends_with(".localhost"),
        Host::Ipv4(address) => address.is_loopback(),
        Host::Ipv6(address) => address.is_loopback(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_address_means_https_unless_it_says_otherwise() {
        for (typed, origin) in [
            ("dash.example.com", "https://dash.example.com"),
            (" https://Dash.Example.com/ ", "https://dash.example.com"),
            ("dash.example.com:8443", "https://dash.example.com:8443"),
            ("https://dash.example.com:443", "https://dash.example.com"),
            ("http://localhost:8080", "http://localhost:8080"),
            ("http://ogcloud.localhost", "http://ogcloud.localhost"),
            ("http://127.0.0.1:9", "http://127.0.0.1:9"),
            ("http://[::1]:9", "http://[::1]:9"),
        ] {
            assert_eq!(
                Origin::parse(typed).map(|o| o.to_string()).as_deref(),
                Ok(origin),
                "{typed}"
            );
        }
    }

    #[test]
    fn what_is_no_plain_secure_address_is_refused() {
        for (typed, reason) in [
            ("", OriginError::NoAddress),
            ("my network", OriginError::NoAddress),
            ("http://dash.example.com", OriginError::NotSecure),
            ("http://localhost.example.com", OriginError::NotSecure),
            ("ftp://dash.example.com", OriginError::NotSecure),
            ("file:///etc/passwd", OriginError::NoAddress),
            (
                "https://dash.example.com/groups",
                OriginError::NotOnlyOrigin,
            ),
            ("https://dash.example.com?a=1", OriginError::NotOnlyOrigin),
            ("https://me@dash.example.com", OriginError::NotOnlyOrigin),
        ] {
            assert_eq!(Origin::parse(typed), Err(reason), "{typed}");
        }
    }

    #[test]
    fn only_its_own_pages_belong_to_it() {
        let origin = Origin::parse("dash.example.com").expect("an address");
        let holds = |url: &str| origin.holds(&Url::parse(url).expect("a url"));
        assert!(holds("https://dash.example.com/groups?x=1#y"));
        for foreign in [
            "http://dash.example.com/",
            "https://dash.example.com:8443/",
            "https://dash.example.com.evil.example/",
            "https://dash.example.com@evil.example/",
            "about:blank",
            "data:text/html,x",
        ] {
            assert!(!holds(foreign), "{foreign}");
        }
    }
}

use std::fmt;

use serde::{Deserialize, Serialize};
use url::{Host, Url};

/// A network's address: where its dashboard and its API answer (D-0098).
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(try_from = "String", into = "String")]
pub struct Origin(Url);

/// Why an address names no network.
#[derive(Debug, Eq, PartialEq, thiserror::Error)]
pub enum OriginError {
    #[error("this is not an address")]
    NoAddress,
    #[error("a network's address starts with https://")]
    NotSecure,
}

impl Origin {
    /// Reads what somebody typed or copied from their browser, of which only the origin counts; without a scheme it
    /// means https. Plain http is for this computer only.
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
        let origin = url.origin().ascii_serialization();
        Url::parse(&origin)
            .map(Self)
            .map_err(|_| OriginError::NoAddress)
    }

    /// The address of [page] on this network; it is one of ours, with or without a query, never something typed.
    pub fn at(&self, page: &str) -> Url {
        let (path, query) = page.split_once('?').unzip();
        let mut url = self.0.clone();
        url.set_path(path.unwrap_or(page));
        url.set_query(query);
        url
    }

    pub fn holds(&self, url: &Url) -> bool {
        self.0.origin() == url.origin()
    }

    /// The part people know a network by.
    pub fn host(&self) -> &str {
        self.0.host_str().unwrap_or_default()
    }

    pub fn is_secure(&self) -> bool {
        self.0.scheme() == "https"
    }
}

impl TryFrom<String> for Origin {
    type Error = OriginError;

    fn try_from(stored: String) -> Result<Self, OriginError> {
        Self::parse(&stored)
    }
}

impl From<Origin> for String {
    fn from(origin: Origin) -> Self {
        origin.to_string()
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
            (
                "https://dash.example.com/groups/lobby?section=templates#x",
                "https://dash.example.com",
            ),
            (
                "https://a.example@dash.example.com",
                "https://dash.example.com",
            ),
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
        ] {
            assert_eq!(Origin::parse(typed), Err(reason), "{typed}");
        }
    }

    #[test]
    fn a_page_may_have_a_query() {
        let origin = Origin::parse("dash.example.com").expect("an address");
        for (page, address) in [
            ("/", "https://dash.example.com/"),
            ("/groups/a%2Fb", "https://dash.example.com/groups/a%2Fb"),
            (
                "/activity?section=alerts",
                "https://dash.example.com/activity?section=alerts",
            ),
        ] {
            assert_eq!(origin.at(page).as_str(), address);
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

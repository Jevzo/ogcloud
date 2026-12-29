use std::collections::HashMap;

use serde::{Deserialize, Serialize};

use crate::{
    auth::AnswerPages,
    contract::AlertEvent,
    notices::Notice,
    watch::{Standing, Summary},
};

const CATALOG: &str = include_str!("../../../../packages/i18n/src/locales/en/desktop.json");
/// The dashboard's own words for alerts and problems.
const DASHBOARD: &str = include_str!("../../../../packages/i18n/src/locales/en/web.json");
const TOKENS: &str = include_str!("../../../../packages/tokens/src/generated/variables.css");
const ANSWER: &str = include_str!("answer.html");

const CRASH_LOOP_PAUSED: &str = "group.crash-loop-paused";
const SAVE_FAILED: &str = "group.save-failed";

/// What the app says outside its own pages, from the catalogs those read too (D-0050).
pub struct Texts {
    own: Own,
    dashboard: Dashboard,
}

#[derive(Deserialize)]
struct Own {
    browser: BrowserTexts,
    #[cfg(target_os = "macos")]
    menu: MenuTexts,
    notices: NoticeTexts,
    standing: StandingTexts,
    tray: TrayTexts,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct BrowserTexts {
    signed_in: AnswerText,
    turned_down: AnswerText,
}

#[derive(Deserialize)]
struct AnswerText {
    title: String,
    text: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct NoticeTexts {
    back: String,
    downloaded: String,
    download_failed: String,
    job_failed: String,
    lost: String,
    problem: String,
    #[serde(rename = "reports_one")]
    one_report: String,
    #[serde(rename = "reports_other")]
    reports: String,
    signed_out: String,
    update: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct StandingTexts {
    connecting: String,
    lost: String,
    maintenance: String,
    online: String,
    players: String,
    #[serde(rename = "problems_one")]
    one_problem: String,
    #[serde(rename = "problems_other")]
    problems: String,
    #[serde(rename = "servers_one")]
    one_server: String,
    #[serde(rename = "servers_other")]
    servers: String,
    signed_out: String,
}

/// The menu bar's own words; the system names what it does itself.
#[cfg(target_os = "macos")]
#[derive(Deserialize)]
pub struct MenuTexts {
    pub edit: String,
    pub file: String,
    pub settings: String,
    pub view: String,
    pub window: String,
}

#[derive(Deserialize)]
pub struct TrayTexts {
    pub networks: String,
    pub notifications: String,
    pub open: String,
    pub quit: String,
    pub settings: String,
    update: String,
    updating: String,
}

impl TrayTexts {
    pub fn update(&self, version: &str) -> String {
        filled(&self.update, &[("version", version)])
    }

    pub fn updating(&self, version: &str) -> String {
        filled(&self.updating, &[("version", version)])
    }
}

#[derive(Deserialize)]
struct Dashboard {
    alerts: AlertTexts,
    problems: HashMap<String, ProblemText>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct AlertTexts {
    crash_loop_paused: String,
    save_failed: String,
    other: String,
}

#[derive(Deserialize)]
struct ProblemText {
    title: String,
}

/// A network's standing for the app's own pages (src/app.ts).
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct Glance {
    state: State,
    text: String,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
enum State {
    Connecting,
    SignedOut,
    Lost,
    Online,
    Maintenance,
    Problems,
}

impl Texts {
    pub fn load() -> serde_json::Result<Self> {
        Ok(Self {
            own: serde_json::from_str(CATALOG)?,
            dashboard: serde_json::from_str(DASHBOARD)?,
        })
    }

    pub fn tray(&self) -> &TrayTexts {
        &self.own.tray
    }

    #[cfg(target_os = "macos")]
    pub fn menu(&self) -> &MenuTexts {
        &self.own.menu
    }

    pub fn answer_pages(&self) -> AnswerPages {
        AnswerPages {
            signed_in: self.own.browser.signed_in.page(),
            turned_down: self.own.browser.turned_down.page(),
        }
    }

    pub fn notice(&self, notice: &Notice) -> String {
        let texts = &self.own.notices;
        match notice {
            Notice::Alert(alert) => self.alert(alert),
            Notice::Problem(kind) => {
                let known = self.dashboard.problems.get(kind);
                let title = known.map_or(kind, |problem| &problem.title);
                filled(&texts.problem, &[("problem", title)])
            }
            Notice::JobFailed(message) => filled(&texts.job_failed, &[("message", message)]),
            Notice::Reports(waiting) => counted(*waiting, &texts.one_report, &texts.reports),
            Notice::Lost => texts.lost.clone(),
            Notice::Back => texts.back.clone(),
            Notice::SignedOut => texts.signed_out.clone(),
            Notice::Downloaded(file) => filled(&texts.downloaded, &[("file", file)]),
            Notice::DownloadFailed(file) => filled(&texts.download_failed, &[("file", file)]),
        }
    }

    pub fn update_notice(&self, version: &str) -> String {
        filled(&self.own.notices.update, &[("version", version)])
    }

    fn alert(&self, alert: &AlertEvent) -> String {
        let texts = &self.dashboard.alerts;
        let template = match alert.kind.as_str() {
            CRASH_LOOP_PAUSED => &texts.crash_loop_paused,
            SAVE_FAILED => &texts.save_failed,
            _ => &texts.other,
        };
        let reason = alert.attributes.get("reason").map_or("", String::as_str);
        let values = [
            ("subject", alert.subject_id.as_str()),
            ("reason", reason),
            ("kind", &alert.kind),
        ];
        filled(template, &values)
    }

    /// The one thing worth knowing about a network.
    pub fn headline(&self, standing: &Standing) -> String {
        let texts = &self.own.standing;
        match standing {
            Standing::Connecting => texts.connecting.clone(),
            Standing::SignedOut => texts.signed_out.clone(),
            Standing::Lost => texts.lost.clone(),
            Standing::Online(None) => texts.online.clone(),
            Standing::Online(Some(summary)) => {
                let values = [
                    ("players", grouped(summary.players)),
                    ("maxPlayers", grouped(summary.max_players)),
                ];
                filled(&texts.players, &values)
            }
        }
    }

    /// How a network stands, in the few words a list has room for: what is wrong with it, or else its headline.
    pub fn glance(&self, standing: &Standing) -> Glance {
        let state = match standing {
            Standing::Connecting => State::Connecting,
            Standing::SignedOut => State::SignedOut,
            Standing::Lost => State::Lost,
            Standing::Online(Some(summary)) if !summary.problems.is_empty() => {
                let text = self.problems(summary.problems.len());
                return Glance {
                    state: State::Problems,
                    text,
                };
            }
            Standing::Online(Some(summary)) if summary.maintenance => {
                let text = self.own.standing.maintenance.clone();
                return Glance {
                    state: State::Maintenance,
                    text,
                };
            }
            Standing::Online(_) => State::Online,
        };
        Glance {
            state,
            text: self.headline(standing),
        }
    }

    /// What there is to say beyond the headline.
    pub fn details(&self, summary: &Summary) -> Vec<String> {
        let texts = &self.own.standing;
        let mut details = vec![counted(summary.servers, &texts.one_server, &texts.servers)];
        if summary.maintenance {
            details.push(texts.maintenance.clone());
        }
        details
    }

    pub fn problems(&self, count: usize) -> String {
        let texts = &self.own.standing;
        let count = i32::try_from(count).unwrap_or(i32::MAX);
        counted(count, &texts.one_problem, &texts.problems)
    }
}

impl AnswerText {
    fn page(&self) -> String {
        ANSWER
            .replace("{title}", &self.title)
            .replace("{text}", &self.text)
            .replace("{tokens}", TOKENS)
    }
}

/// At most that many characters, with a mark where some are missing.
pub fn cut(text: &str, longest: usize) -> String {
    if text.chars().count() <= longest {
        return text.to_owned();
    }
    let kept: String = text.chars().take(longest - 1).collect();
    format!("{kept}…")
}

/// Fills i18next's placeholders. A value is never searched for placeholders of its own.
fn filled(template: &str, values: &[(&str, impl AsRef<str>)]) -> String {
    let mut text = String::new();
    let mut rest = template;
    while let Some((before, after)) = rest.split_once("{{") {
        let Some((name, after)) = after.split_once("}}") else {
            break;
        };
        text.push_str(before);
        if let Some((_, value)) = values.iter().find(|(known, _)| *known == name) {
            text.push_str(value.as_ref());
        }
        rest = after;
    }
    text.push_str(rest);
    text
}

fn counted(count: i32, one: &str, other: &str) -> String {
    let template = if count == 1 { one } else { other };
    filled(template, &[("count", grouped(count))])
}

/// 12,345, as the dashboard writes numbers.
fn grouped(number: i32) -> String {
    let digits = number.unsigned_abs().to_string();
    let mut text = String::from(if number < 0 { "-" } else { "" });
    for (index, digit) in digits.chars().enumerate() {
        if index > 0 && (digits.len() - index).is_multiple_of(3) {
            text.push(',');
        }
        text.push(digit);
    }
    text
}

#[cfg(test)]
mod tests {
    use super::*;

    fn texts() -> Texts {
        Texts::load().expect("the catalogs")
    }

    fn alert(kind: &str, attributes: &[(&str, &str)]) -> Notice {
        let attributes = attributes
            .iter()
            .map(|(name, value)| ((*name).to_owned(), (*value).to_owned()));
        Notice::Alert(AlertEvent {
            kind: kind.to_owned(),
            subject_id: "lobby".to_owned(),
            attributes: attributes.collect(),
        })
    }

    #[test]
    fn the_answer_pages_are_filled() {
        let pages = texts().answer_pages();
        for page in [pages.signed_in, pages.turned_down] {
            for unfilled in ["{title}", "{text}", "{tokens}"] {
                assert!(!page.contains(unfilled), "{unfilled}");
            }
            assert!(page.contains("--og-page:"));
        }
    }

    #[test]
    fn a_notice_says_what_happened() {
        let texts = texts();
        for (notice, text) in [
            (
                alert(CRASH_LOOP_PAUSED, &[]),
                "lobby is paused after repeated failed starts",
            ),
            (
                alert(SAVE_FAILED, &[("reason", "{{subject}} is full")]),
                "lobby stopped without saving its files: {{subject}} is full",
            ),
            (alert("later", &[]), "later on lobby"),
            (
                Notice::Problem("NO_LEADER".to_owned()),
                "No controller is at work.",
            ),
            (Notice::Problem("LATER".to_owned()), "LATER."),
            (
                Notice::JobFailed("lobby did not come back".to_owned()),
                "A job failed: lobby did not come back",
            ),
            (
                Notice::Downloaded("lobby.tar.gz".to_owned()),
                "lobby.tar.gz is in your downloads.",
            ),
        ] {
            assert_eq!(texts.notice(&notice), text);
        }
    }

    #[test]
    fn a_standing_is_told_in_numbers() {
        let texts = texts();
        let summary = Summary {
            players: 1_234_567,
            max_players: 100,
            servers: 1,
            maintenance: true,
            problems: Vec::new(),
        };
        assert_eq!(
            texts.details(&summary),
            ["1 server running", "In maintenance"]
        );
        let standing = Standing::Online(Some(summary.clone()));
        assert_eq!(
            texts.glance(&standing),
            Glance {
                state: State::Maintenance,
                text: "In maintenance".to_owned()
            }
        );
        assert_eq!(
            texts.headline(&Standing::Online(Some(summary))),
            "1,234,567 of 100 players"
        );
        assert_eq!(texts.headline(&Standing::Online(None)), "Online");
        assert_eq!(texts.problems(2), "2 problems need attention");
    }
}

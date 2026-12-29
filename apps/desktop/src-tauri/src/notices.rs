//! What is worth telling somebody who does not look at a network's window.

use std::time::Duration;

use serde::{Deserialize, Serialize};
use tokio::time::Instant;
use url::Url;

use crate::{
    allowance::{Allowance, Allowances},
    choice::PROBLEMS_PAGE,
    contract::AlertEvent,
    watch::{News, Standing},
};

/// A network that is away for less, as during an update or while this computer changes its connection, is no news.
const PATIENCE: Duration = Duration::from_secs(60);
const GROUP_ALERTS: &str = "group.";

/// What somebody wants to be told about a network.
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Wishes {
    /// Off keeps the others as they are, for when it is switched on again.
    pub on: bool,
    pub alerts: bool,
    pub failed_jobs: bool,
    pub reports: bool,
    pub connection: bool,
    pub downloads: bool,
}

/// One of them.
#[derive(Clone, Copy, Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Wish {
    On,
    Alerts,
    FailedJobs,
    Reports,
    Connection,
    Downloads,
}

impl Default for Wishes {
    fn default() -> Self {
        Self {
            on: true,
            alerts: true,
            failed_jobs: true,
            reports: true,
            connection: true,
            downloads: true,
        }
    }
}

impl Wishes {
    /// Changes one alone, since somebody may change two faster than a page shows the first.
    pub fn change(&mut self, wish: Wish, on: bool) {
        let changed = match wish {
            Wish::On => &mut self.on,
            Wish::Alerts => &mut self.alerts,
            Wish::FailedJobs => &mut self.failed_jobs,
            Wish::Reports => &mut self.reports,
            Wish::Connection => &mut self.connection,
            Wish::Downloads => &mut self.downloads,
        };
        *changed = on;
    }

    pub fn include(self, notice: &Notice) -> bool {
        self.on
            && match notice {
                Notice::Alert(_) | Notice::Problem(_) => self.alerts,
                Notice::JobFailed(_) => self.failed_jobs,
                Notice::Reports(_) => self.reports,
                Notice::Lost | Notice::Back | Notice::SignedOut => self.connection,
                Notice::Downloaded(_) | Notice::DownloadFailed(_) => self.downloads,
            }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub enum Notice {
    Alert(AlertEvent),
    /// Something keeps the platform itself from working, by its kind.
    Problem(String),
    JobFailed(String),
    /// Players reported somebody, and this many cases wait now.
    Reports(i32),
    Lost,
    Back,
    /// Nobody watches the network any more until somebody signs in.
    SignedOut,
    /// The name of the file.
    Downloaded(String),
    DownloadFailed(String),
}

impl Notice {
    /// How many of its kind a network may bring. Those without a limit are told once and must not get lost.
    pub fn allowance<'a>(&self, all: &'a Allowances) -> Option<&'a Allowance> {
        match self {
            Self::Lost | Self::Back | Self::SignedOut => None,
            Self::Reports(_) => Some(&all.reports),
            _ => Some(&all.notices),
        }
    }

    /// The dashboard's page it is about; without one, its window opens where it is.
    pub fn page(&self) -> Option<String> {
        match self {
            // The dashboard lists only alerts that came while it was open, but shows on a group's page what is wrong.
            Self::Alert(alert) if alert.kind.starts_with(GROUP_ALERTS) => {
                Some(group_page(&alert.subject_id))
            }
            Self::Alert(_) | Self::Problem(_) => Some(PROBLEMS_PAGE.to_owned()),
            Self::JobFailed(_) => Some("/activity?section=jobs".to_owned()),
            Self::Reports(_) => Some("/cases".to_owned()),
            Self::Lost
            | Self::Back
            | Self::SignedOut
            | Self::Downloaded(_)
            | Self::DownloadFailed(_) => None,
        }
    }
}

fn group_page(id: &str) -> String {
    // Only for its encoding of whatever the network calls a group.
    let Ok(mut page) = Url::parse("https://network/groups") else {
        return "/groups".to_owned();
    };
    if let Ok(mut segments) = page.path_segments_mut() {
        segments.push(id);
    }
    page.path().to_owned()
}

/// Makes notices of one network's news.
#[derive(Default)]
pub struct Reporter {
    lost: Option<Loss>,
    watching: bool,
    /// Those told already or there from the start, which the tray shows.
    problems: Option<Vec<String>>,
    /// How many waited when they were last counted.
    cases: Option<i32>,
}

struct Loss {
    since: Instant,
    told: bool,
}

impl Reporter {
    pub fn hear(&mut self, news: &News, now: Instant) -> Vec<Notice> {
        match news {
            News::Alert(alert) => vec![Notice::Alert(alert.clone())],
            News::JobFailed(message) => vec![Notice::JobFailed(message.clone())],
            News::Cases(waiting) => {
                let known = self.cases.replace(*waiting);
                let more = known.is_some_and(|known| known < *waiting);
                more.then_some(Notice::Reports(*waiting))
                    .into_iter()
                    .collect()
            }
            News::Standing(standing) => self.look_at(standing, now),
        }
    }

    fn look_at(&mut self, standing: &Standing, now: Instant) -> Vec<Notice> {
        match standing {
            Standing::Connecting => Vec::new(),
            Standing::SignedOut => {
                self.lost = None;
                // Whoever signs in next may see others.
                self.cases = None;
                match std::mem::take(&mut self.watching) {
                    true => vec![Notice::SignedOut],
                    false => Vec::new(),
                }
            }
            Standing::Lost => {
                let lost = self.lost.get_or_insert(Loss {
                    since: now,
                    told: false,
                });
                if lost.told || now - lost.since < PATIENCE {
                    return Vec::new();
                }
                lost.told = true;
                vec![Notice::Lost]
            }
            Standing::Online(summary) => {
                self.watching = true;
                let mut notices = Vec::new();
                if self.lost.take().is_some_and(|lost| lost.told) {
                    notices.push(Notice::Back);
                }
                if let Some(summary) = summary {
                    let known = self.problems.replace(summary.problems.clone());
                    let new = |problem: &&String| {
                        known.as_ref().is_some_and(|known| !known.contains(problem))
                    };
                    let new = summary.problems.iter().filter(new);
                    notices.extend(new.cloned().map(Notice::Problem));
                }
                notices
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use std::collections::HashMap;

    use super::*;
    use crate::watch::Summary;

    fn online(problems: &[&str]) -> News {
        News::Standing(Standing::Online(Some(Summary {
            players: 1,
            max_players: 10,
            servers: 1,
            maintenance: false,
            problems: problems.iter().copied().map(str::to_owned).collect(),
        })))
    }

    fn alert(kind: &str, subject: &str) -> Notice {
        Notice::Alert(AlertEvent {
            kind: kind.to_owned(),
            subject_id: subject.to_owned(),
            attributes: HashMap::new(),
        })
    }

    #[test]
    fn a_network_is_lost_after_a_minute_and_told_once() {
        let mut reporter = Reporter::default();
        let start = Instant::now();
        let mut lost_after = |seconds| {
            reporter.hear(
                &News::Standing(Standing::Lost),
                start + Duration::from_secs(seconds),
            )
        };
        assert_eq!(lost_after(0), []);
        assert_eq!(lost_after(59), []);
        assert_eq!(lost_after(61), [Notice::Lost]);
        assert_eq!(lost_after(91), []);

        assert_eq!(reporter.hear(&online(&[]), start), [Notice::Back]);
        assert_eq!(reporter.hear(&online(&[]), start), []);
    }

    #[test]
    fn a_short_loss_is_no_news() {
        let mut reporter = Reporter::default();
        let start = Instant::now();
        for seconds in [0, 100, 200] {
            let now = start + Duration::from_secs(seconds);
            assert_eq!(reporter.hear(&News::Standing(Standing::Lost), now), []);
            assert_eq!(reporter.hear(&online(&[]), now), []);
        }
    }

    #[test]
    fn a_problem_is_told_when_it_appears() {
        let mut reporter = Reporter::default();
        let now = Instant::now();
        assert_eq!(reporter.hear(&online(&["OLD"]), now), []);
        assert_eq!(
            reporter.hear(&online(&["OLD", "NEW"]), now),
            [Notice::Problem("NEW".to_owned())]
        );
        assert_eq!(reporter.hear(&online(&["NEW"]), now), []);
        assert_eq!(
            reporter.hear(&online(&["NEW", "OLD"]), now),
            [Notice::Problem("OLD".to_owned())]
        );
    }

    #[test]
    fn cases_are_told_when_more_wait_than_before() {
        let mut reporter = Reporter::default();
        let now = Instant::now();
        let mut told = |waiting| reporter.hear(&News::Cases(waiting), now);
        assert_eq!(told(2), []);
        assert_eq!(told(3), [Notice::Reports(3)]);
        assert_eq!(told(3), []);
        assert_eq!(told(1), []);
        assert_eq!(told(2), [Notice::Reports(2)]);

        reporter.hear(&News::Standing(Standing::SignedOut), now);
        assert_eq!(reporter.hear(&News::Cases(5), now), []);
    }

    #[test]
    fn an_ended_login_is_told_once_and_only_where_one_was() {
        let mut reporter = Reporter::default();
        let now = Instant::now();
        let signed_out = News::Standing(Standing::SignedOut);
        assert_eq!(reporter.hear(&signed_out, now), []);
        reporter.hear(&online(&[]), now);
        assert_eq!(reporter.hear(&signed_out, now), [Notice::SignedOut]);
        assert_eq!(reporter.hear(&signed_out, now), []);
    }

    #[test]
    fn a_notice_leads_to_its_page() {
        for (notice, page) in [
            (
                alert("group.crash-loop-paused", "lobby"),
                Some("/groups/lobby"),
            ),
            (
                alert("group.save-failed", "../users?x"),
                Some("/groups/..%2Fusers%3Fx"),
            ),
            (alert("later", "x"), Some("/activity?section=alerts")),
            (
                Notice::Problem("NO_LEADER".to_owned()),
                Some("/activity?section=alerts"),
            ),
            (
                Notice::JobFailed(String::new()),
                Some("/activity?section=jobs"),
            ),
            (Notice::Reports(1), Some("/cases")),
            (Notice::Lost, None),
        ] {
            assert_eq!(notice.page().as_deref(), page, "{notice:?}");
        }
    }

    #[test]
    fn nobody_hears_what_they_turned_off() {
        let all = Wishes::default();
        let notices = [
            alert("group.crash-loop-paused", "lobby"),
            Notice::JobFailed(String::new()),
            Notice::Lost,
            Notice::Downloaded(String::new()),
        ];
        let told = |wishes: Wishes| notices.each_ref().map(|notice| wishes.include(notice));
        assert_eq!(told(all), [true; 4]);
        assert_eq!(told(Wishes { on: false, ..all }), [false; 4]);
        assert_eq!(
            told(Wishes {
                alerts: false,
                connection: false,
                ..all
            }),
            [false, true, false, true]
        );
    }
}

use serde::Deserialize;

use crate::auth::AnswerPages;

const CATALOG: &str = include_str!("../../../../packages/i18n/src/locales/en/desktop.json");
const TOKENS: &str = include_str!("../../../../packages/tokens/src/generated/tokens.css");
const ANSWER: &str = include_str!("answer.html");

/// What the app says outside its own pages, from the catalog they read too (D-0050).
#[derive(Deserialize)]
pub struct Texts {
    browser: BrowserTexts,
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

impl Texts {
    pub fn load() -> serde_json::Result<Self> {
        serde_json::from_str(CATALOG)
    }

    pub fn answer_pages(&self) -> AnswerPages {
        AnswerPages {
            signed_in: self.browser.signed_in.page(),
            turned_down: self.browser.turned_down.page(),
        }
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_catalog_holds_every_text_the_app_needs() {
        let pages = Texts::load().expect("the catalog").answer_pages();
        for page in [pages.signed_in, pages.turned_down] {
            for unfilled in ["{title}", "{text}", "{tokens}"] {
                assert!(!page.contains(unfilled), "{unfilled}");
            }
            assert!(page.contains("--og-page:"));
        }
    }
}

use std::sync::Mutex;

use tauri::{AppHandle, Manager};

use crate::{
    held::Deed,
    hub::{Hub, lock},
    updates, windows,
};

/// Why the app ends.
#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq)]
pub enum Ending {
    Quit,
    /// Another version takes this one's place.
    Update,
}

/// The end of the app that is under way, if one is, and the window whose page asks somebody about it first.
#[derive(Default)]
pub struct UnderWay(Mutex<Option<(Ending, Option<String>)>>);

impl UnderWay {
    pub fn is_any(&self) -> bool {
        lock(&self.0).is_some()
    }

    fn begin(&self, ending: Ending) {
        *lock(&self.0) = Some((ending, None));
    }

    fn wait_for(&self, window: &str) {
        if let Some((_, asking)) = lock(&self.0).as_mut() {
            *asking = Some(window.to_owned());
        }
    }

    /// What goes on once a window has closed. One that nobody waits for says nothing about the page that asked, on which
    /// somebody may have stayed.
    fn after(&self, window: &str) -> Option<Ending> {
        let under_way = lock(&self.0);
        let (ending, asking) = under_way.as_ref()?;
        (asking.as_deref() == Some(window)).then_some(*ending)
    }

    /// Somebody goes on with the app.
    pub fn call_off(&self) {
        *lock(&self.0) = None;
    }
}

/// Ends the app, as somebody asks for right now, once no page has anything to lose. A page that has asks them itself; once
/// they leave it, its window closes, and `go_on_after` takes over.
pub fn end(app: &AppHandle, ending: Ending) {
    ask_all(app, ending, true);
}

/// The same when it is a while since somebody asked for it, so that nobody insists on anything.
pub fn end_later(app: &AppHandle, ending: Ending) {
    ask_all(app, ending, false);
}

/// Goes on with an end that waited for this window, which is closed now.
pub fn go_on_after(app: &AppHandle, window: &str) {
    if let Some(ending) = app.state::<Hub>().end.after(window) {
        end_later(app, ending);
    }
}

fn ask_all(app: &AppHandle, ending: Ending, insisting: bool) {
    if app.state::<Hub>().updates.is_being_put_in() {
        // Cut off now, it could leave nothing that starts.
        return;
    }
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        let end = &app.state::<Hub>().end;
        end.begin(ending);
        for window in windows::of_networks(&app) {
            if !windows::may_close(&window, Deed::End(ending), insisting).await {
                end.wait_for(window.label());
                return;
            }
        }
        match ending {
            Ending::Quit => app.exit(0),
            Ending::Update => windows::later(&app, |app| Ok(updates::install(app)?)),
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_end_goes_on_only_after_the_window_that_asked() {
        let end = UnderWay::default();
        assert_eq!(end.after("one"), None);

        end.begin(Ending::Quit);
        assert_eq!(end.after("one"), None);
        end.wait_for("one");
        assert_eq!(end.after("two"), None);
        assert_eq!(end.after("one"), Some(Ending::Quit));

        end.begin(Ending::Update);
        assert_eq!(end.after("one"), None);
    }

    #[test]
    fn an_end_that_is_called_off_waits_for_nothing() {
        let end = UnderWay::default();
        end.begin(Ending::Quit);
        end.wait_for("one");
        end.call_off();
        assert!(!end.is_any());
        assert_eq!(end.after("one"), None);

        end.wait_for("one");
        assert!(!end.is_any());
    }
}

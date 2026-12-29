//! A network's live updates as the app reads them from its event stream (D-0105).

use serde::de::DeserializeOwned;
use tauri_plugin_log::log;

use crate::contract::{AlertEvent, JobEvent};

#[derive(Clone, Debug, PartialEq)]
pub enum Event {
    /// Something the overview counts has changed.
    Changed,
    Job(JobEvent),
    Alert(AlertEvent),
    /// A case was opened, changed or deleted.
    Case,
}

/// Puts events together from whatever pieces the connection brings (the format of Server-Sent Events).
#[derive(Default)]
pub struct EventReader {
    line: Vec<u8>,
    name: String,
    data: String,
}

impl EventReader {
    /// What of an unfinished event is held already.
    pub fn held(&self) -> usize {
        self.line.len() + self.data.len()
    }

    pub fn read(&mut self, piece: &[u8]) -> Vec<Event> {
        let mut events = Vec::new();
        for &byte in piece {
            if byte != b'\n' {
                self.line.push(byte);
                continue;
            }
            let line = std::mem::take(&mut self.line);
            events.extend(self.end_line(&String::from_utf8_lossy(&line)));
        }
        events
    }

    fn end_line(&mut self, line: &str) -> Option<Event> {
        let line = line.strip_suffix('\r').unwrap_or(line);
        if line.is_empty() {
            let name = std::mem::take(&mut self.name);
            return understood(&name, &std::mem::take(&mut self.data));
        }
        let (field, value) = line.split_once(':').unwrap_or((line, ""));
        let value = value.strip_prefix(' ').unwrap_or(value);
        match field {
            "event" => value.clone_into(&mut self.name),
            "data" => {
                if !self.data.is_empty() {
                    self.data.push('\n');
                }
                self.data.push_str(value);
            }
            // A line without a field is a comment, which keeps the connection open.
            _ => {}
        }
        None
    }
}

fn understood(name: &str, data: &str) -> Option<Event> {
    match name {
        "server" | "scaling" => Some(Event::Changed),
        "job" => parsed(name, data).map(Event::Job),
        "alert" => parsed(name, data).map(Event::Alert),
        "case" => Some(Event::Case),
        // A newer network may send more.
        _ => None,
    }
}

fn parsed<T: DeserializeOwned>(name: &str, data: &str) -> Option<T> {
    serde_json::from_str(data)
        .inspect_err(|error| log::warn!("Skipping an event {name} of an unknown shape: {error}"))
        .ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn job(state: &str, message: &str) -> Event {
        Event::Job(JobEvent {
            state: state.to_owned(),
            message: message.to_owned(),
        })
    }

    #[test]
    fn events_come_out_whole_however_they_arrive() {
        let stream = ":opened\n\nevent:job\ndata:{\"state\":\"FAILED\",\"message\":\"Größe\",\"more\":1}\n\n\
                      event: server\r\ndata: {}\r\n\r\n:keep-alive\n\n";
        let expected = [job("FAILED", "Größe"), Event::Changed];
        for size in [1, 2, 7, stream.len()] {
            let mut reader = EventReader::default();
            let events: Vec<_> = stream
                .as_bytes()
                .chunks(size)
                .flat_map(|piece| reader.read(piece))
                .collect();
            assert_eq!(events, expected, "in pieces of {size}");
            assert_eq!(reader.held(), 0);
        }
    }

    #[test]
    fn data_may_span_lines() {
        let mut reader = EventReader::default();
        let events =
            reader.read(b"event: job\ndata: {\"state\":\"RUNNING\",\ndata: \"message\":\"\"}\n\n");
        assert_eq!(events, [job("RUNNING", "")]);
    }

    #[test]
    fn what_nobody_knows_is_skipped_and_the_rest_still_read() {
        let mut reader = EventReader::default();
        let events = reader.read(
            b"event: later\ndata: {}\n\nevent: alert\ndata: {\"kind\":1}\n\ndata: {}\n\nevent: scaling\ndata: {}\n\nevent: case\ndata: {}\n\n",
        );
        assert_eq!(events, [Event::Changed, Event::Case]);
    }
}

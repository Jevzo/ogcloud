export const MINUTE_MS = 60_000;
export const HOUR_MS = 60 * MINUTE_MS;
export const DAY_MS = 24 * HOUR_MS;

/** A moment as the API writes it. */
export const iso = (at: number) => new Date(at).toISOString();

/** Players, loads and heartbeats change without an event (D-0105), so what shows them is read again this often. */
export const LIVE_REFRESH_MS = 10_000;

/** The controller samples the history once a minute (D-0213). */
export const HISTORY_REFRESH_MS = 60_000;

/** Events carry a running job's progress too; reading it covers those lost to at-most-once delivery (D-0105). */
export const RUNNING_REFRESH_MS = 3_000;

/** A player's session follows a change of it through Kafka, so what shows it is read once more after this. */
export const SESSION_FOLLOWS_MS = 2_000;

/** When a group starts and stops servers: the settings of its page in the dashboard. */
export interface Scaling {
  fewest: number;
  most: number;
  playersPerServer: number;
  /** Shares of the group's slots, from 0 to 1. */
  startAbove: number;
  stopBelow: number;
}

export type ServerState = "starting" | "running" | "stopping" | "crashed";

export interface ServerLoad {
  id: number;
  state: ServerState;
  players: number;
  /** When it took on its state. */
  since: number;
}

export interface Decision {
  start: number;
  /** Too few were left, or those that run fill up. */
  reason: "fewest" | "load";
  stop: number[];
}

const NOTHING: Decision = { start: 0, reason: "load", stop: [] };

/** What the controller's Autoscaler decides for a dynamic group, whose servers all wait for players here. */
export function decide(
  { fewest, most, playersPerServer, startAbove, stopBelow }: Scaling,
  servers: readonly ServerLoad[],
): Decision {
  const running = servers.filter(({ state }) => state === "running");
  const starting = servers.filter(({ state }) => state === "starting").length;
  const active = servers.filter(({ state }) => state !== "crashed").length;
  const available = running.length + starting;
  if (available < fewest && active < most)
    return {
      start: Math.min(fewest - available, most - active),
      reason: "fewest",
      stop: [],
    };

  const players = running.reduce((sum, server) => sum + server.players, 0);
  const load = (count: number) =>
    players === 0 ? 0 : players / (count * playersPerServer);
  if (load(available) > startAbove)
    return active < most ? { start: 1, reason: "load", stop: [] } : NOTHING;
  if (load(running.length) >= stopBelow) return NOTHING;

  // The rest stay below the middle of both thresholds, so that none has to start again right after.
  const middle = (startAbove + stopBelow) / 2;
  let surplus = Math.max(running.length - fewest, 0);
  while (surplus > 0 && load(running.length - surplus) > middle) surplus--;
  return {
    ...NOTHING,
    stop: running
      .filter((server) => server.players === 0)
      .sort((one, other) => other.since - one.since)
      .slice(0, surplus)
      .map(({ id }) => id),
  };
}

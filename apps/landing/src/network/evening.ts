import type { GroupId } from "./network.ts";
import { wishes } from "./network.ts";
import { decide, type Scaling, type ServerLoad } from "./scaling.ts";

export interface Moment {
  /** Minutes after the first one. */
  minute: number;
  servers: Readonly<Record<GroupId, number>>;
}

/** Minutes between two moments, and how long the evening lasts: from 6 pm to 3 am. */
const INTERVAL = 15;
const LENGTH = 9 * 60;
const QUIET = 24;
/** Players at the busiest minute above the quiet ones, when that is, and how fast it fills up and empties. */
const RUSH = { players: 300, minute: 190, before: 85, after: 120 };

const LOBBY: Scaling = {
  fewest: 2,
  most: 20,
  playersPerServer: 50,
  startAbove: 0.8,
  stopBelow: 0.5,
};
const BEDWARS: Scaling = {
  fewest: 1,
  most: 40,
  playersPerServer: 16,
  startAbove: 0.8,
  stopBelow: 0.5,
};

function online(minute: number): number {
  const spread = minute < RUSH.minute ? RUSH.before : RUSH.after;
  return Math.round(
    QUIET +
      RUSH.players * Math.exp(-(((minute - RUSH.minute) / spread) ** 2) / 2),
  );
}

/** How many servers a group ends up with once nothing is left to decide, its players filling one after the other. */
function settle(scaling: Scaling, players: number, before: number): number {
  let count = before;
  for (;;) {
    const servers: ServerLoad[] = Array.from({ length: count }, (_, id) => ({
      id,
      state: "running",
      players: Math.min(
        Math.max(players - id * scaling.playersPerServer, 0),
        scaling.playersPerServer,
      ),
      since: id,
    }));
    const { start, stop } = decide(scaling, servers);
    if (start === 0 && stop.length === 0) return count;
    count += start - stop.length;
  }
}

/** The servers of one evening, by the same rules as everything else. */
export function evening(): Moment[] {
  let lobby = LOBBY.fewest;
  let waiting = BEDWARS.fewest;
  return Array.from({ length: LENGTH / INTERVAL + 1 }, (_, index) => {
    const minute = index * INTERVAL;
    const wished = wishes(online(minute));
    lobby = settle(LOBBY, wished.lobby, lobby);
    // A full server's round begins, and from then on it counts no more as one for whoever comes next.
    const rounds = Math.floor(wished.bedwars / BEDWARS.playersPerServer);
    waiting = settle(
      BEDWARS,
      wished.bedwars % BEDWARS.playersPerServer,
      waiting,
    );
    return {
      minute,
      servers: { lobby, bedwars: rounds + waiting, survival: 1 },
    };
  });
}

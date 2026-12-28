import type {
  GroupView,
  ServerView,
  ServerVitalsView,
} from "@ogcloud/api-client";
import { servers as firstServers, MOCK_NOW } from "../mocks/fixtures.ts";
import { MIB } from "../quantity.ts";
import { crowdOf, type Person } from "./crowd.ts";

/** Much faster than real ones, which take half a minute, so that a visitor sees what their click did. */
const START_MS = 6_000;
const STOP_MS = 6_000;
/** People beyond those on a server, who come and go. */
const SPARE = 3;
const SWING = 2;
const SWING_MS = 11_000;
const HEARTBEAT_MS = 3_000;
const BYPASSING = new Set(["owner", "admin"]);

/** A server and everybody who may be on it, those who are there first. */
export interface Machine {
  view: ServerView;
  people: Person[];
  /** How many are there, give or take those who come and go. */
  players: number;
  /** When it has started, or is gone. */
  changesAt?: number | undefined;
}

const iso = (at: number) => new Date(at).toISOString();

export function firstMachines(): Machine[] {
  const backends = firstServers.filter(
    ({ groupType }) => groupType !== "PROXY",
  );
  const crowd = crowdOf(
    backends.reduce((sum, { players }) => sum + players + SPARE, 0),
  );
  const machines = firstServers.map(
    (view): Machine => ({
      view,
      people: [],
      players: view.players,
      changesAt: view.state === "RUNNING" ? undefined : MOCK_NOW + START_MS,
    }),
  );
  // Round robin, so the people of the screenshots stand on several servers.
  const open = machines.filter(({ view }) => view.groupType !== "PROXY");
  let next = 0;
  while (crowd.length > 0) {
    const machine = open[next % open.length];
    if (machine === undefined) break;
    if (machine.people.length < machine.players + SPARE)
      machine.people.push(...crowd.splice(0, 1));
    next += 1;
  }
  return machines;
}

let made = 0;

export function startMachine(group: GroupView, now: number): Machine {
  made += 1;
  const tail = (0xa40000 + made * 0x1b3d).toString(16).padStart(6, "0");
  return {
    people: [],
    players: 0,
    changesAt: now + START_MS,
    view: {
      id: `0195b1d2-7c4e-7a10-9f3e-2b8d4c${tail}`,
      displayName: `${group.id}-${tail}`,
      groupId: group.id,
      groupType: group.type,
      profileId: group.settings.profileId,
      runtime: group.runtime,
      state: "STARTING",
      stateSince: iso(now),
      players: 0,
      maxPlayers: group.settings.scaling.playersPerServer,
      gameState: group.type === "DYNAMIC" ? "LOBBY" : null,
      startedAt: null,
      lastHeartbeatAt: null,
      vitals: null,
    },
  };
}

export function stopMachine(machine: Machine, now: number): void {
  machine.changesAt = now + STOP_MS;
  machine.view = { ...machine.view, state: "DRAINING", stateSince: iso(now) };
}

export function markRunning(machine: Machine, now: number): void {
  machine.changesAt = undefined;
  machine.view = {
    ...machine.view,
    state: "RUNNING",
    stateSince: iso(now),
    startedAt: iso(now),
  };
}

export const isUp = ({ view }: Machine) =>
  view.state === "RUNNING" || view.state === "DRAINING";

export const isRunning = ({ view }: Machine) => view.state === "RUNNING";

/** Who is on a server now: a few come and go all the time. In maintenance only those who may pass stay. */
export function peopleOn(
  machine: Machine,
  now: number,
  closed: boolean,
): Person[] {
  if (!isUp(machine)) return [];
  const { people, players, view } = machine;
  const steady = players === 0 || players >= view.maxPlayers;
  const phase = Number.parseInt(view.id.slice(-2), 16);
  const swing = steady
    ? 0
    : Math.round(SWING * Math.sin(now / SWING_MS + phase));
  const there = people.slice(0, Math.max(0, players + swing));
  return closed ? there.filter(({ rankId }) => BYPASSING.has(rankId)) : there;
}

/** Ticks and memory of a server at this moment; each has a temper of its own, taken from its id. */
function vitalsAt(view: ServerView, now: number): ServerVitalsView {
  const temper = Number.parseInt(view.id.slice(-2), 16);
  const wave = Math.sin(now / SWING_MS + temper);
  const first = view.vitals;
  const used = first?.memoryUsedBytes ?? (430 + temper) * MIB;
  const proxy = view.groupType === "PROXY";
  const mspt = first?.mspt ?? 12 + (temper % 9);
  return {
    tps: proxy ? null : (first?.tps ?? 20),
    mspt: proxy ? null : Math.max(2, mspt + wave * 1.5),
    memoryUsedBytes: Math.round(used + wave * 24 * MIB),
    memoryMaxBytes: first?.memoryMaxBytes ?? 1_348 * MIB,
  };
}

export function viewAt(
  { view }: Machine,
  players: number,
  now: number,
): ServerView {
  if (view.state !== "RUNNING" && view.state !== "DRAINING") return view;
  return {
    ...view,
    players,
    lastHeartbeatAt: iso(now - HEARTBEAT_MS),
    vitals: vitalsAt(view, now),
  };
}

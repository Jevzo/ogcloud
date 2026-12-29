import type {
  GroupView,
  ServerView,
  ServerVitalsView,
} from "@ogcloud/api-client";
import {
  groups as firstGroups,
  servers as firstServers,
  MOCK_NOW,
} from "../mocks/fixtures.ts";
import { MIB } from "../quantity.ts";
import { crowdOf, type Person } from "./crowd.ts";

/** Much faster than real ones, which take half a minute, so that a visitor sees what their click did. */
const START_MS = 6_000;
const STOP_MS = 6_000;
const FIRST_GAME_LEFT_MS = 45_000;
/** Pace of the slow up and down that keeps the numbers from standing still. */
export const SWING_MS = 11_000;
const HEARTBEAT_MS = 3_000;

/** A server and who plays on it; a proxy's people are those whose `proxyId` names it. */
export interface Machine {
  view: ServerView;
  people: Person[];
  /** When it has started, or may be gone. */
  changesAt?: number | undefined;
  /** For how many steps it has been waiting for its last players to go. */
  waited?: number;
  /** When its running game is over. */
  gameEndsAt?: number | undefined;
}

const iso = (at: number) => new Date(at).toISOString();

export const isProxy = ({ view }: Machine) => view.groupType === "PROXY";
export const isRunning = ({ view }: Machine) => view.state === "RUNNING";
export const isRequested = ({ view }: Machine) => view.state === "REQUESTED";
export const isStarting = ({ view }: Machine) => view.state === "STARTING";
export const isStopping = ({ view }: Machine) => view.state === "DRAINING";
/** What the overview counts as pending. */
export const isComing = (machine: Machine) =>
  isRequested(machine) || isStarting(machine);
export const isInGame = ({ view }: Machine) =>
  view.gameState === "INGAME" || view.gameState === "ENDING";

/** The servers of the screenshots with their players, and `spare` more people who are not online yet. */
export function firstMachines(
  spare: number,
  banned: (person: Person) => boolean,
): {
  machines: Machine[];
  away: Person[];
} {
  let games = 0;
  const machines = firstServers.map((view): Machine => {
    const machine: Machine = { view, people: [] };
    if (view.state !== "RUNNING") machine.changesAt = MOCK_NOW + START_MS;
    else if (isInGame(machine)) {
      games += 1;
      machine.gameEndsAt = MOCK_NOW + games * FIRST_GAME_LEFT_MS;
    }
    return machine;
  });
  const proxies = machines.filter(isProxy);
  const backends = machines.filter((machine) => !isProxy(machine));
  const online = backends.reduce((sum, { view }) => sum + view.players, 0);
  const people = crowdOf(online + spare);
  const crowd = people.filter((person) => !banned(person));
  const away = [...crowd.splice(online), ...people.filter(banned)];
  crowd.forEach((person, index) => {
    person.proxyId = proxies[index % proxies.length]?.view.id ?? null;
  });
  // Round robin, so the people of the screenshots stand on several servers.
  while (crowd.length > 0)
    for (const { people, view } of backends)
      if (people.length < view.players) people.push(...crowd.splice(0, 1));
  // Only who may pass maintenance can be on a server that is in it.
  for (const { settings, id } of firstGroups)
    if (settings.maintenance)
      for (const { people, view } of backends)
        if (view.groupId === id)
          for (const person of people) person.rankId = "admin";
  return { machines, away };
}

let made = 0;

export function requestMachine(group: GroupView, now: number): Machine {
  made += 1;
  const tail = (0xa40000 + made * 0x1b3d).toString(16).padStart(6, "0");
  return {
    people: [],
    view: {
      id: `0195b1d2-7c4e-7a10-9f3e-2b8d4c${tail}`,
      displayName: `${group.id}-${tail}`,
      groupId: group.id,
      groupType: group.type,
      profileId: group.settings.profileId,
      runtime: group.runtime,
      state: "REQUESTED",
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

export function startMachine(machine: Machine, now: number): void {
  machine.changesAt = now + START_MS;
  machine.view = { ...machine.view, state: "STARTING", stateSince: iso(now) };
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
  machine: Machine,
  players: number,
  now: number,
): ServerView {
  const { view } = machine;
  if (isComing(machine)) return view;
  return {
    ...view,
    players,
    lastHeartbeatAt: iso(now - HEARTBEAT_MS),
    vitals: vitalsAt(view, now),
  };
}

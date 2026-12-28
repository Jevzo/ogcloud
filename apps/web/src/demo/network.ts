import type {
  AuditEntryView,
  CreateGroupRequest,
  DeletedGroupView,
  GroupOverview,
  GroupSettings,
  GroupView,
  JobView,
  LoadHistoryView,
  NetworkSettingsFields,
  NetworkSettingsView,
  NpcSettings,
  NpcView,
  OnlinePlayerView,
  OverviewView,
  PermissionGroupSettings,
  PermissionGroupView,
  PlayerView,
  RankView,
  ScalingLogView,
  SearchResult,
  ServerView,
  SetRankRequest,
  TransferRequest,
} from "@ogcloud/api-client";
import { HttpStatus } from "../http.ts";
import * as first from "../mocks/fixtures.ts";
import { settingsWithIcon } from "../mocks/icon.ts";
import type { Person } from "./crowd.ts";
import { Refusal } from "./refusal.ts";
import {
  firstMachines,
  isRunning,
  isUp,
  type Machine,
  markRunning,
  peopleOn,
  startMachine,
  stopMachine,
  viewAt,
} from "./servers.ts";

const SCALE_EVERY_MS = 3_000;
const JOB_STEP_MS = 4_000;
/** How many players a new server draws from a crowded one, each time the demo looks. */
const DRAWN = 2;
const RECENT = 10;
const FOUND = 5;
const DURATION_PARTS = /(\d+)([YMwdhms])/g;
const SECONDS: Readonly<Record<string, number>> = {
  Y: 31_536_000,
  M: 2_592_000,
  w: 604_800,
  d: 86_400,
  h: 3_600,
  m: 60,
  s: 1,
};

const DONE: Readonly<Record<string, string>> = {
  "group.delete": "The group is deleted, it can be restored for 7 days",
};
const REPLACED = "Every server was replaced";

const iso = (at: number) => new Date(at).toISOString();

function gone(what: string): never {
  throw new Refusal(HttpStatus.NOT_FOUND, `There is no such ${what}`);
}

function taken(id: string): never {
  throw new Refusal(HttpStatus.CONFLICT, `"${id}" exists already`);
}

/** Puts the new one in the old one's place. */
function replace<T extends { id: string }>(list: T[], next: T): T {
  const index = list.findIndex(({ id }) => id === next.id);
  if (index >= 0) list[index] = next;
  return next;
}

function without<T extends { id: string }>(list: T[], id: string): void {
  const index = list.findIndex((item) => item.id === id);
  if (index >= 0) list.splice(index, 1);
}

/**
 * The network of the public demo: it starts as the one in the screenshots and changes with what a visitor does, until
 * they load the page again. Time moves on whenever it is read, so nothing runs while nobody looks.
 */
export class DemoNetwork {
  readonly #now: () => number;
  readonly #groups = structuredClone(first.groups);
  readonly #deleted = structuredClone(first.deletedGroups);
  readonly #npcs = structuredClone(first.npcs);
  readonly #ranks = structuredClone(first.permissionGroups);
  readonly #audit = structuredClone(first.auditEntries);
  readonly #scaling = structuredClone(first.overview.recentScaling);
  readonly #paused = new Set(["skywars"]);
  readonly #machines = firstMachines();
  readonly #away: Person[] = [];
  readonly #jobs: { job: JobView; since: number }[];
  #settings = settingsWithIcon;
  #scaledAt = 0;
  #made = 0;

  constructor(now: () => number) {
    this.#now = now;
    // An import that never ends would look broken; the other jobs go on by themselves.
    this.#jobs = first.jobs
      .filter(
        ({ kind, state }) => kind !== "template.import" || state !== "RUNNING",
      )
      .map((job) => ({ job, since: now() }));
  }

  // What the pages read.

  servers(groupId?: string | null, state?: string | null): ServerView[] {
    const now = this.#settle();
    const online = this.#online(now);
    const proxies = this.#machines.filter(
      (machine) => machine.view.groupType === "PROXY" && isRunning(machine),
    );
    return this.#machines
      .map((machine) => {
        const share = proxies.indexOf(machine);
        const players =
          machine.view.groupType === "PROXY"
            ? Math.floor((online + share) / Math.max(1, proxies.length)) *
              (share < 0 ? 0 : 1)
            : peopleOn(machine, now, this.#closed(machine)).length;
        return viewAt(machine, players, now);
      })
      .filter(
        (server) =>
          (!groupId || server.groupId === groupId) &&
          (!state || server.state === state),
      );
  }

  server(id: string): ServerView {
    return this.servers().find((server) => server.id === id) ?? gone("server");
  }

  overview(): OverviewView {
    const servers = this.servers();
    const groups = this.#groups.map((group): GroupOverview => {
      const own = servers.filter(({ groupId }) => groupId === group.id);
      const running = own.filter(({ state }) => state === "RUNNING");
      return {
        id: group.id,
        type: group.type,
        maintenance: group.settings.maintenance,
        crashLoopPaused: this.#paused.has(group.id),
        saveFailed: false,
        running: running.length,
        pending: own.filter(({ state }) => state === "STARTING").length,
        players: own.reduce((sum, { players }) => sum + players, 0),
        capacity: running.length * group.settings.scaling.playersPerServer,
      };
    });
    const byState: Record<string, number> = {};
    for (const { state } of servers) byState[state] = (byState[state] ?? 0) + 1;
    return {
      ...first.overview,
      playersOnline: this.#online(this.#now()),
      maxPlayers: this.#settings.settings.maxPlayers,
      maintenance: this.#settings.settings.maintenance,
      serversByState: byState,
      groups,
      recentScaling: this.#scaling.slice(0, RECENT),
    };
  }

  /** The day before, for the whole network or a group's share of it, which ends with what is there now. */
  history(groupId?: string | null): LoadHistoryView {
    const { groups, playersOnline } = this.overview();
    const group = groups.find(({ id }) => id === groupId);
    const players = group?.players ?? playersOnline;
    const running =
      group?.running ?? groups.reduce((sum, { running: own }) => sum + own, 0);
    const { points } = first.loadHistory();
    const last = points.at(-1);
    if (last === undefined) return { points };
    return {
      points: points.map((point) => {
        const share = point === last ? 1 : point.players / last.players;
        return {
          at: point.at,
          players: Math.round(players * share),
          running: Math.max(Math.min(running, 1), Math.round(running * share)),
        };
      }),
    };
  }

  online(name?: string | null, serverId?: string | null): OnlinePlayerView[] {
    const start = name?.toLowerCase() ?? "";
    return this.#present().filter(
      (player) =>
        player.name.toLowerCase().startsWith(start) &&
        (!serverId ||
          player.session.serverId === serverId ||
          player.session.proxyId === serverId),
    );
  }

  players(name?: string | null): PlayerView[] {
    const start = name?.toLowerCase() ?? "";
    const now = this.#now();
    const sessions = new Map(
      this.#present().map(({ uuid, session }) => [uuid, session]),
    );
    return this.#everybody()
      .filter((person) => person.name.toLowerCase().startsWith(start))
      .map((person) => {
        const session = sessions.get(person.uuid) ?? null;
        return {
          uuid: person.uuid,
          name: person.name,
          permissionGroupId: person.rankId,
          rankExpiresAt: person.rankExpiresAt,
          firstSeenAt: iso(person.firstSeenAt),
          lastSeenAt: iso(session === null ? person.connectedAt : now),
          session,
        };
      });
  }

  player(uuid: string): PlayerView {
    return (
      this.players().find((player) => player.uuid === uuid) ?? gone("player")
    );
  }

  search(text: string): SearchResult {
    const wanted = text.toLowerCase();
    return {
      groups: this.#groups
        .map(({ id }) => id)
        .filter((id) => id.includes(wanted)),
      servers: this.servers()
        .filter(({ displayName }) => displayName.includes(wanted))
        .slice(0, FOUND),
      players: this.players(text)
        .slice(0, FOUND)
        .map(({ uuid, name, session }) => ({
          uuid,
          name,
          online: session != null,
        })),
    };
  }

  groups = (): GroupView[] => this.#groups;
  deletedGroups = (): DeletedGroupView[] => this.#deleted;
  npcs = (groupId?: string | null): NpcView[] =>
    this.#npcs.filter(
      ({ settings }) => !groupId || settings.groupId === groupId,
    );
  ranks = (): PermissionGroupView[] => this.#ranks;
  settings = (): NetworkSettingsView => this.#settings;
  scaling = (groupId?: string | null): ScalingLogView[] =>
    this.#scaling.filter((entry) => !groupId || entry.groupId === groupId);
  audit = (): AuditEntryView[] => this.#audit;

  group(id: string): GroupView {
    return this.#groups.find((group) => group.id === id) ?? gone("group");
  }

  npc(id: string): NpcView {
    return this.#npcs.find((npc) => npc.id === id) ?? gone("NPC");
  }

  rank(id: string): PermissionGroupView {
    return this.#ranks.find((rank) => rank.id === id) ?? gone("rank");
  }

  jobs(): JobView[] {
    const now = this.#now();
    return this.#jobs.map(({ job, since }) => {
      if (job.state !== "RUNNING") return job;
      const steps =
        job.completedSteps + Math.floor((now - since) / JOB_STEP_MS);
      if (steps < job.totalSteps) return { ...job, completedSteps: steps };
      const left = job.totalSteps - job.completedSteps;
      return {
        ...job,
        state: "SUCCEEDED",
        completedSteps: job.totalSteps,
        message: DONE[job.kind] ?? REPLACED,
        finishedAt: iso(since + left * JOB_STEP_MS),
      };
    });
  }

  // What a visitor changes.

  record(action: string, targetId: string, metadata: Record<string, string>) {
    this.#audit.unshift({
      id: this.#id("b"),
      occurredAt: iso(this.#now()),
      actor: "user:mira",
      action,
      targetType: action.split("/")[3] ?? "",
      targetId,
      metadata,
    });
  }

  requestServer(groupId: string): string {
    const now = this.#settle();
    const group = this.group(groupId);
    const own = this.#machines.filter(({ view }) => view.groupId === groupId);
    if (own.length >= group.settings.scaling.maxInstances)
      throw new Refusal(
        HttpStatus.CONFLICT,
        `${groupId} already has all the servers it may have (${group.settings.scaling.maxInstances})`,
      );
    const machine = startMachine(group, now);
    this.#machines.push(machine);
    return machine.view.id;
  }

  stopServer(id: string): void {
    const now = this.#settle();
    const machine = this.#machine(id);
    if (isUp(machine)) stopMachine(machine, now);
    else this.#remove(machine);
  }

  killServer(id: string): void {
    this.#settle();
    this.#remove(this.#machine(id));
  }

  /** Moves everybody on a server, or disconnects them when no target is named. */
  transferAll(id: string, target: TransferRequest): void {
    const now = this.#settle();
    const machine = this.#machine(id);
    const leaving = peopleOn(machine, now, false);
    this.#move(machine, leaving, target);
  }

  transfer(uuid: string, target: TransferRequest): void {
    this.#settle();
    for (const machine of this.#machines) {
      const person = machine.people.find((somebody) => somebody.uuid === uuid);
      if (person === undefined) continue;
      this.#move(machine, [person], target);
      return;
    }
    gone("player");
  }

  setRank(
    uuid: string,
    { permissionGroupId, duration }: SetRankRequest,
  ): RankView {
    const person =
      this.#everybody().find((somebody) => somebody.uuid === uuid) ??
      gone("player");
    this.rank(permissionGroupId);
    const seconds = [...duration.matchAll(DURATION_PARTS)].reduce(
      (sum, [, count, unit]) =>
        sum + Number(count) * (SECONDS[unit ?? ""] ?? 0),
      0,
    );
    person.rankId = permissionGroupId;
    person.rankExpiresAt =
      seconds === 0 ? null : iso(this.#now() + seconds * 1_000);
    return { permissionGroupId, expiresAt: person.rankExpiresAt };
  }

  createGroup({ id, type, settings }: CreateGroupRequest): GroupView {
    if (this.#groups.some((group) => group.id === id)) taken(id);
    const group = {
      id,
      type,
      settings,
      runtime: runtimeOf(settings),
      version: 0,
    };
    this.#groups.push(group);
    return group;
  }

  updateGroup(id: string, settings: GroupSettings): GroupView {
    const group = this.group(id);
    this.#emptyWhenClosed(group, settings.maintenance);
    return replace(this.#groups, {
      ...group,
      settings,
      runtime: runtimeOf(settings),
      version: group.version + 1,
    });
  }

  setMaintenance(id: string, maintenance: boolean): GroupView {
    return this.updateGroup(id, { ...this.group(id).settings, maintenance });
  }

  deleteGroup(id: string): JobView {
    const now = this.#settle();
    const group = this.group(id);
    if (id === this.#settings.settings.defaultGroupId)
      throw new Refusal(
        HttpStatus.CONFLICT,
        `${id} is where players join; choose another default group first`,
      );
    for (const machine of this.#machines)
      if (machine.view.groupId === id) stopMachine(machine, now);
    without(this.#groups, id);
    this.#deleted.unshift({ group, deletedAt: iso(now) });
    return this.startJob("group.delete", { groupId: id }, 1);
  }

  restoreGroup(id: string): GroupView {
    const index = this.#deleted.findIndex(({ group }) => group.id === id);
    const [found] = index < 0 ? [] : this.#deleted.splice(index, 1);
    if (found === undefined) return gone("group");
    this.#groups.push(found.group);
    return found.group;
  }

  resumeGroup(id: string): void {
    this.#paused.delete(id);
  }

  updateNetwork(settings: NetworkSettingsFields): NetworkSettingsView {
    this.#settings = {
      ...this.#settings,
      settings,
      version: this.#settings.version + 1,
    };
    return this.#settings;
  }

  createNpc(settings: NpcSettings): NpcView {
    const npc = { id: this.#id("a"), settings, version: 0 };
    this.#npcs.push(npc);
    return npc;
  }

  updateNpc(id: string, settings: NpcSettings): NpcView {
    const { version } = this.npc(id);
    return replace(this.#npcs, { id, settings, version: version + 1 });
  }

  deleteNpc(id: string): void {
    without(this.#npcs, this.npc(id).id);
  }

  createRank(
    id: string,
    settings: PermissionGroupSettings,
  ): PermissionGroupView {
    if (this.#ranks.some((rank) => rank.id === id)) taken(id);
    this.#ranks.push({ id, settings, version: 0 });
    return this.updateRank(id, settings);
  }

  updateRank(
    id: string,
    settings: PermissionGroupSettings,
  ): PermissionGroupView {
    const { version } = this.rank(id);
    if (settings.defaultGroup)
      for (const other of [...this.#ranks])
        if (other.id !== id && other.settings.defaultGroup)
          replace(this.#ranks, {
            ...other,
            settings: { ...other.settings, defaultGroup: false },
          });
    return replace(this.#ranks, { id, settings, version: version + 1 });
  }

  deleteRank(id: string): void {
    const fallback = this.#ranks.find(({ settings }) => settings.defaultGroup);
    if (fallback === undefined || this.rank(id) === fallback)
      throw new Refusal(
        HttpStatus.CONFLICT,
        "The default group cannot be deleted",
      );
    for (const person of this.#everybody())
      if (person.rankId === id) {
        person.rankId = fallback.id;
        person.rankExpiresAt = null;
      }
    without(this.#ranks, id);
  }

  startJob(
    kind: string,
    payload: Record<string, string>,
    totalSteps: number,
  ): JobView {
    const now = this.#now();
    const job: JobView = {
      id: this.#id("c"),
      kind,
      state: "RUNNING",
      payload,
      completedSteps: 0,
      totalSteps: Math.max(1, totalSteps),
      message: "Replacing the first servers",
      createdBy: "user:mira",
      createdAt: iso(now),
      startedAt: iso(now),
      finishedAt: null,
    };
    this.#jobs.unshift({ job, since: now });
    return job;
  }

  // How time moves on.

  #settle(): number {
    const now = this.#now();
    for (const machine of [...this.#machines]) {
      if (machine.changesAt === undefined || machine.changesAt > now) continue;
      if (machine.view.state === "STARTING") markRunning(machine, now);
      else this.#remove(machine);
    }
    if (now - this.#scaledAt >= SCALE_EVERY_MS) {
      this.#scaledAt = now;
      for (const group of this.#groups) this.#scale(group, now);
    }
    return now;
  }

  /** Keeps a group at its fewest servers, one more at a time, and lets a new server draw players from a crowded one. */
  #scale(group: GroupView, now: number): void {
    const { scaling, maintenance } = group.settings;
    if (
      maintenance ||
      this.#settings.settings.maintenance ||
      this.#paused.has(group.id)
    )
      return;
    const own = this.#machines.filter(({ view }) => view.groupId === group.id);
    const staying = own.filter(({ view }) => view.state !== "DRAINING");
    if (staying.length < Math.min(scaling.minOnline, scaling.maxInstances)) {
      const machine = startMachine(group, now);
      this.#machines.push(machine);
      this.#scaling.unshift({
        id: this.#id("0"),
        occurredAt: iso(now),
        groupId: group.id,
        action: "START",
        serverId: machine.view.id,
        reason: group.type === "STATIC" ? "STATIC" : "MIN_ONLINE",
      });
    }
    if (group.type !== "DYNAMIC") return;
    const byPlayers = staying
      .filter(isRunning)
      .sort((a, b) => a.players - b.players);
    const [quiet, crowded] = [byPlayers[0], byPlayers.at(-1)];
    if (
      quiet !== undefined &&
      crowded !== undefined &&
      quiet.players < crowded.players / 2
    )
      this.#put(this.#take(crowded, crowded.people.slice(0, DRAWN)), quiet);
  }

  #machine(id: string): Machine {
    return this.#machines.find(({ view }) => view.id === id) ?? gone("server");
  }

  /** Whether only those who may pass maintenance are there, as nobody else has anywhere to go. */
  #closed({ view }: Machine): boolean {
    const { maintenance, defaultGroupId } = this.#settings.settings;
    return (
      maintenance ||
      (view.groupId === defaultGroupId &&
        this.#groups.some(
          ({ id, settings }) => id === defaultGroupId && settings.maintenance,
        ))
    );
  }

  #backends(): Machine[] {
    return this.#machines.filter(({ view }) => view.groupType !== "PROXY");
  }

  #online(now: number): number {
    return this.#backends().reduce(
      (sum, machine) =>
        sum + peopleOn(machine, now, this.#closed(machine)).length,
      0,
    );
  }

  #present(): OnlinePlayerView[] {
    const now = this.#settle();
    const proxies = this.#machines.filter(
      (machine) => machine.view.groupType === "PROXY" && isRunning(machine),
    );
    return this.#backends()
      .flatMap((machine) =>
        peopleOn(machine, now, this.#closed(machine)).map((person) => ({
          person,
          serverId: machine.view.id,
        })),
      )
      .sort((a, b) => a.person.uuid.localeCompare(b.person.uuid))
      .map(({ person, serverId }, index) => ({
        uuid: person.uuid,
        name: person.name,
        session: {
          proxyId: proxies[index % proxies.length]?.view.id ?? "",
          serverId,
          permissionGroupId: person.rankId,
          connectedAt: iso(person.connectedAt),
        },
      }));
  }

  #everybody(): Person[] {
    return [
      ...this.#machines.flatMap(({ people }) => people),
      ...this.#away,
    ].sort((a, b) => a.uuid.localeCompare(b.uuid));
  }

  #take(machine: Machine, leaving: readonly Person[]): Person[] {
    const uuids = new Set(leaving.map(({ uuid }) => uuid));
    const there = new Set(
      machine.people.slice(0, machine.players).map(({ uuid }) => uuid),
    );
    machine.people = machine.people.filter(({ uuid }) => !uuids.has(uuid));
    machine.players -= leaving.filter(({ uuid }) => there.has(uuid)).length;
    return [...leaving];
  }

  #put(arriving: readonly Person[], machine: Machine): void {
    machine.people.unshift(...arriving);
    machine.players += arriving.length;
  }

  /** Sends people on to the servers of a group with the most room, or off the network when there is none. */
  #spread(people: readonly Person[], groupId: string): void {
    for (const person of people) {
      const [roomiest] = this.#machines
        .filter(
          (machine) =>
            machine.view.groupId === groupId &&
            isRunning(machine) &&
            machine.players < machine.view.maxPlayers,
        )
        .sort((a, b) => a.players - b.players);
      if (roomiest === undefined) this.#away.push(person);
      else this.#put([person], roomiest);
    }
  }

  #move(
    from: Machine,
    people: readonly Person[],
    { serverId, groupId }: TransferRequest,
  ): void {
    if (serverId) {
      const target = this.#machine(serverId);
      if (target !== from) this.#put(this.#take(from, people), target);
    } else if (groupId) {
      if (from.view.groupId !== groupId)
        this.#spread(this.#take(from, people), groupId);
    } else this.#away.push(...this.#take(from, people));
  }

  #remove(machine: Machine): void {
    this.#machines.splice(this.#machines.indexOf(machine), 1);
    this.#spread(machine.people, this.#settings.settings.defaultGroupId);
  }

  #emptyWhenClosed({ id, settings }: GroupView, closing: boolean): void {
    const { defaultGroupId } = this.#settings.settings;
    if (!closing || settings.maintenance || id === defaultGroupId) return;
    for (const machine of this.#machines)
      if (machine.view.groupId === id)
        this.#spread(this.#take(machine, [...machine.people]), defaultGroupId);
  }

  #id(kind: string): string {
    this.#made += 1;
    return `0195b1d2-7c4e-7a10-9f3e-0000${kind.padStart(4, "0")}${(0xf000 + this.#made).toString(16)}`;
  }
}

function runtimeOf({ profileId }: GroupSettings): string {
  return (
    first.runtimeProfiles.find(({ id }) => id === profileId)?.name ?? profileId
  );
}

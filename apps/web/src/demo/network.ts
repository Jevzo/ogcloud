import type {
  AuditEntryView,
  CreateGroupRequest,
  DeletedGroupView,
  GroupOverview,
  GroupSettings,
  GroupView,
  JobView,
  LoadHistoryView,
  LoadPointView,
  NetworkSettingsFields,
  NetworkSettingsView,
  NpcSettings,
  NpcView,
  OnlinePlayerView,
  OverviewView,
  PermissionGroupSettings,
  PermissionGroupView,
  PlayerView,
  PortalSettings,
  PortalView,
  PunishmentView,
  PunishRequest,
  RankView,
  ScalingLogView,
  SearchResult,
  ServerView,
  SetRankRequest,
  TemplateVersionView,
  TransferAllRequest,
  TransferRequest,
  UserView,
} from "@ogcloud/api-client";
import { HttpStatus } from "../http.ts";
import * as first from "../mocks/fixtures.ts";
import { settingsWithIcon } from "../mocks/icon.ts";
import { packNameOf } from "../mocks/modrinth.ts";
import { DAY_MS, iso, MINUTE_MS } from "../timing.ts";
import { Cases } from "./cases.ts";
import type { Person } from "./crowd.ts";
import { Moderation } from "./moderation.ts";
import { gone, Refusal, taken } from "./refusal.ts";
import { isComing, isRunning, type Machine, viewAt } from "./servers.ts";
import { World } from "./world.ts";

const PACK_FILES = 94;
const FILES_A_SECOND = 8;
/** Versions a group keeps beside the active one (D-0043). */
const KEPT_VERSIONS = 3;
const SAVED_BYTES = 187_400_000;
const RECENT = 10;
const FOUND = 5;
const BYPASS = "ogcloud.maintenance.bypass";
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

const activeOnly = (version: TemplateVersionView, activeId: string) => ({
  ...version,
  active: version.id === activeId,
});

/** Whether a permission node of a rank covers `wanted`, wildcards included (D-0326). */
function grants(node: string, wanted: string): boolean {
  const own = node.toLowerCase();
  return (
    own === "*" ||
    own === wanted ||
    (own.endsWith(".*") && wanted.startsWith(own.slice(0, -1)))
  );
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

/** How a job stands now. */
type Progress = (now: number, job: JobView) => Partial<JobView>;

/**
 * The network of the public demo: it starts as the one in the screenshots and changes with what a visitor does, until
 * they load the page again. Time moves on whenever it is read, so nothing runs while nobody looks.
 */
export class DemoNetwork {
  readonly #now: () => number;
  readonly #groups = structuredClone(first.groups);
  readonly #deleted = structuredClone(first.deletedGroups);
  readonly #npcs = structuredClone(first.npcs);
  readonly #portals = structuredClone(first.portals);
  readonly #ranks = structuredClone(first.permissionGroups);
  readonly #audit = structuredClone(first.auditEntries);
  readonly #scaling = structuredClone(first.overview.recentScaling);
  readonly #paused = new Set(["skywars"]);
  readonly #templates = new Map(
    [...first.groups, ...first.deletedGroups.map(({ group }) => group)].map(
      ({ id }) => [id, first.templatesOf(id)],
    ),
  );
  // One that is still running in the screenshots would never end here.
  readonly #jobs = first.jobs.filter(({ state }) => state !== "RUNNING");
  readonly #running = new Map<string, Progress>();
  readonly #replacing = new Map<string, readonly string[]>();
  readonly #world: World;
  readonly moderation: Moderation;
  readonly cases: Cases;
  readonly #start: OverviewView;
  readonly #samples: { at: number; overview: OverviewView }[] = [];
  #settings = settingsWithIcon;
  #made = 0;

  constructor(now: () => number) {
    this.#now = now;
    this.moderation = new Moderation(now, () => this.#id("f"));
    this.cases = new Cases(now, () => this.#id("5"));
    this.#world = new World(
      {
        groups: () => this.#groups,
        defaultGroupId: () => this.#settings.settings.defaultGroupId,
        closed: () => this.#settings.settings.maintenance,
        mayPass: ({ rankId }) => this.#mayPass(rankId),
        banned: ({ uuid }) => this.moderation.isBanned(uuid),
        paused: (groupId) => this.#paused.has(groupId),
        rolling: (groupId) =>
          [...this.#replacing.values()].some((ids) => ids.includes(groupId)),
        scaled: (decision, at) =>
          this.#scaling.unshift({
            ...decision,
            id: this.#id("0"),
            occurredAt: iso(at),
          }),
      },
      now(),
    );
    this.#start = this.#overviewAt(now());
  }

  // What the pages read.

  servers(groupId?: string | null, state?: string | null): ServerView[] {
    const now = this.#settle();
    return this.#serversAt(now).filter(
      (server) =>
        (!groupId || server.groupId === groupId) &&
        (!state || server.state === state),
    );
  }

  server(id: string): ServerView {
    return this.servers().find((server) => server.id === id) ?? gone("server");
  }

  overview(): OverviewView {
    return this.#overviewAt(this.#settle());
  }

  /** A made-up day that ends when the visitor came, then what really happened since. */
  history(groupId?: string | null): LoadHistoryView {
    const now = this.#settle();
    const point = (overview: OverviewView, at: number): LoadPointView => ({
      at: iso(at),
      ...loadOf(overview, groupId),
    });
    const [start, whole] = [loadOf(this.#start, groupId), loadOf(this.#start)];
    const before = first
      .loadHistory()
      .points.slice(0, -1)
      .filter(({ at }) => Date.parse(at) >= now - DAY_MS)
      .map(({ at, players, running }) => ({
        at,
        players: Math.round((players * start.players) / whole.players),
        running: Math.max(
          Math.min(start.running, 1),
          Math.round((running * start.running) / whole.running),
        ),
      }));
    return {
      points: [
        ...before,
        ...this.#samples.map(({ at, overview }) => point(overview, at)),
        point(this.#overviewAt(now), now),
      ],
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

  players(name?: string | null, rankId?: string | null): PlayerView[] {
    const start = name?.toLowerCase() ?? "";
    const now = this.#settle();
    const sessions = new Map(
      this.#present().map(({ uuid, session }) => [uuid, session]),
    );
    return this.#world
      .everybody()
      .sort((a, b) => a.uuid.localeCompare(b.uuid))
      .filter((person) => person.name.toLowerCase().startsWith(start))
      .filter((person) => rankId == null || person.rankId === rankId)
      .map((person) => {
        const session = sessions.get(person.uuid) ?? null;
        return {
          uuid: person.uuid,
          name: person.name,
          permissionGroupId: person.rankId,
          rankExpiresAt:
            person.rankEndsAt === null ? null : iso(person.rankEndsAt),
          firstSeenAt: iso(person.firstSeenAt),
          lastSeenAt: iso(session === null ? person.leftAt : now),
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
  portals = (groupId?: string | null): PortalView[] =>
    this.#portals.filter((portal) => !groupId || portal.groupId === groupId);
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

  portal(id: string): PortalView {
    return this.#portals.find((portal) => portal.id === id) ?? gone("portal");
  }

  rank(id: string): PermissionGroupView {
    return this.#ranks.find((rank) => rank.id === id) ?? gone("rank");
  }

  user(id: string): UserView {
    return first.users.find((user) => user.id === id) ?? gone("user");
  }

  templates(groupId: string): TemplateVersionView[] {
    this.#settle();
    return this.#templates.get(groupId) ?? [];
  }

  jobs(): JobView[] {
    this.#settle();
    return this.#jobs;
  }

  // What a visitor changes.

  record(action: string, targetId: string, metadata: Record<string, string>) {
    this.#audit.unshift({
      id: this.#id("b"),
      occurredAt: iso(this.#now()),
      actor: first.OWN_ACTOR,
      action,
      targetType: action.split("/")[3] ?? "",
      targetId,
      metadata,
    });
  }

  requestServer(groupId: string): string {
    const now = this.#settle();
    const group = this.group(groupId);
    const own = this.#machines(groupId).length;
    if (own >= group.settings.scaling.maxInstances)
      throw new Refusal(
        HttpStatus.CONFLICT,
        `${groupId} already has all the servers it may have (${group.settings.scaling.maxInstances})`,
      );
    return this.#world.start(group, now);
  }

  stopServer(id: string): void {
    this.#world.stop(this.#machine(id), this.#settle());
  }

  killServer(id: string): void {
    this.#world.kill(this.#machine(id), this.#settle());
  }

  /** Moves everybody on a server or behind a proxy, or disconnects them when no target is named. */
  transferAll(id: string, target: TransferAllRequest): void {
    const now = this.#settle();
    for (const person of [...this.#world.peopleOn(this.#machine(id))])
      if (target.kickMessage == null) this.#move(person, target);
      else this.#world.kick(person, now);
  }

  transfer(uuid: string, target: TransferRequest): void {
    this.#settle();
    this.#move(this.#online(uuid), target);
  }

  /** A kick or ban also ends their session; the world keeps whoever is banned away. */
  punish(uuid: string, request: PunishRequest): PunishmentView {
    const now = this.#settle();
    const { name, session } = this.player(uuid);
    const online = session != null;
    const punishment = this.moderation.punish(
      { uuid, name, online },
      request,
      this.cases.mineAbout(uuid),
    );
    if (online && punishment.kind !== "MUTE")
      this.#world.kick(this.#online(uuid), now);
    return punishment;
  }

  deleteCase(id: string): void {
    this.cases.delete(id);
    this.moderation.forgetCase(id);
  }

  setRank(
    uuid: string,
    { permissionGroupId, duration }: SetRankRequest,
  ): RankView {
    const person =
      this.#world.everybody().find((somebody) => somebody.uuid === uuid) ??
      gone("player");
    this.rank(permissionGroupId);
    const seconds = [...duration.matchAll(DURATION_PARTS)].reduce(
      (sum, [, count, unit]) =>
        sum + Number(count) * (SECONDS[unit ?? ""] ?? 0),
      0,
    );
    person.rankId = permissionGroupId;
    person.rankEndsAt = seconds === 0 ? null : this.#now() + seconds * 1_000;
    return {
      permissionGroupId,
      expiresAt: person.rankEndsAt === null ? null : iso(person.rankEndsAt),
    };
  }

  createGroup({ id, type, settings }: CreateGroupRequest): GroupView {
    if (this.#groups.some((group) => group.id === id)) taken("Group", id);
    if (this.#deleted.some(({ group }) => group.id === id))
      throw new Refusal(
        HttpStatus.CONFLICT,
        `Group ${id} awaits its purge; restore it instead`,
      );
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
    const changed = replace(this.#groups, {
      ...group,
      settings,
      runtime: runtimeOf(settings),
      version: group.version + 1,
    });
    this.#world.clear(this.#now());
    return changed;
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
    const servers = this.#machines(id);
    for (const machine of servers) this.#world.stop(machine, now);
    without(this.#groups, id);
    this.#deleted.unshift({ group, deletedAt: iso(now) });
    const untilGone = this.#untilGone(
      servers,
      `group ${id} has no servers left`,
    );
    return this.#startJob(
      "group.delete",
      { groupId: id },
      servers.length,
      "Waiting for its servers to stop",
      (at, job) =>
        this.#groups.some((other) => other.id === id)
          ? done(job, at, `group ${id} was restored`)
          : untilGone(at, job),
    );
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
    this.#world.clear(this.#now());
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

  updatePortal(id: string, settings: PortalSettings): PortalView {
    const portal = this.portal(id);
    return replace(this.#portals, {
      ...portal,
      settings,
      version: portal.version + 1,
    });
  }

  deletePortal(id: string): void {
    without(this.#portals, this.portal(id).id);
  }

  createRank(
    id: string,
    settings: PermissionGroupSettings,
  ): PermissionGroupView {
    if (this.#ranks.some((rank) => rank.id === id))
      taken("Permission group", id);
    this.#onlyDefault(id, settings);
    const rank = { id, settings, version: 0 };
    this.#ranks.push(rank);
    return rank;
  }

  updateRank(
    id: string,
    settings: PermissionGroupSettings,
  ): PermissionGroupView {
    const { version } = this.rank(id);
    this.#onlyDefault(id, settings);
    return replace(this.#ranks, { id, settings, version: version + 1 });
  }

  deleteRank(id: string): void {
    if (this.rank(id) === this.#defaultRank())
      throw new Refusal(
        HttpStatus.CONFLICT,
        "The default group cannot be deleted",
      );
    for (const person of this.#world.everybody())
      if (person.rankId === id) this.#toDefaultRank(person);
    without(this.#ranks, id);
  }

  restartGroup(id: string, batch: number): JobView {
    return this.#roll(
      "group.restart",
      { groupId: id },
      batch,
      (machine) => machine.view.groupId === this.group(id).id,
    );
  }

  restartNetwork(batch: number): JobView {
    return this.#roll("network.restart", {}, batch, () => true);
  }

  rollOut(profileId: string, batch: number): JobView {
    return this.#roll(
      "bundle.rollout",
      { profileId },
      batch,
      ({ view }) => view.profileId === profileId,
    );
  }

  /** Saves a server's files as a new version, which a static group uses at once (D-0042). */
  pushTemplate(serverId: string): void {
    const { groupId, groupType } = this.#machine(serverId).view;
    this.#addTemplate(groupId, this.#id("e"), "PUSH", groupType === "STATIC");
  }

  promote(groupId: string, versionId: string): TemplateVersionView {
    const versions = this.templates(groupId).map((version) =>
      activeOnly(version, versionId),
    );
    this.#templates.set(groupId, versions);
    return versions.find(({ active }) => active) ?? gone("template version");
  }

  /** The import of a made-up pack, which ends as a version of the group like a real one. */
  importPack(groupId: string, releaseId: string): JobView {
    const group = this.group(groupId);
    return this.#startJob(
      "template.import",
      { groupId, packFormat: "MODRINTH" },
      PACK_FILES,
      "Reading the pack",
      (now, job) => {
        const files = Math.floor(
          ((now - Date.parse(job.createdAt)) / 1_000) * FILES_A_SECOND,
        );
        if (files < PACK_FILES)
          return {
            completedSteps: files,
            message: `Adding file ${files + 1} of ${PACK_FILES}`,
          };
        const active = group.type === "STATIC";
        this.#addTemplate(groupId, job.id, "IMPORT", active);
        return done(
          job,
          now,
          `${packNameOf(releaseId)}: ${PACK_FILES} files imported, ${active ? "new servers start from it" : "make it active to use it"}`,
        );
      },
    );
  }

  // How it all hangs together.

  #settle(): number {
    const now = this.#now();
    this.#world.settle(now);
    for (const [id, progress] of [...this.#running]) {
      const job = this.#jobs.find((candidate) => candidate.id === id);
      if (job === undefined) continue;
      const next = replace(this.#jobs, { ...job, ...progress(now, job) });
      if (next.state !== "RUNNING") {
        this.#running.delete(id);
        this.#replacing.delete(id);
      }
    }
    for (const person of this.#world.everybody())
      if (person.rankEndsAt !== null && person.rankEndsAt <= now)
        this.#toDefaultRank(person);
    if (now - (this.#samples.at(-1)?.at ?? now - MINUTE_MS) >= MINUTE_MS) {
      this.#samples.push({ at: now, overview: this.#overviewAt(now) });
      if (this.#samples.length * MINUTE_MS > DAY_MS) this.#samples.shift();
    }
    return now;
  }

  #serversAt(now: number): ServerView[] {
    return this.#world
      .machines()
      .map((machine) =>
        viewAt(machine, this.#world.peopleOn(machine).length, now),
      );
  }

  #overviewAt(now: number): OverviewView {
    const servers = this.#serversAt(now);
    const groups = this.#groups.map((group): GroupOverview => {
      const own = servers.filter(({ groupId }) => groupId === group.id);
      const running = own.filter(({ state }) => state === "RUNNING").length;
      const stopping = own.filter(({ state }) => state === "DRAINING").length;
      return {
        id: group.id,
        type: group.type,
        maintenance: group.settings.maintenance,
        crashLoopPaused: this.#paused.has(group.id),
        lastFailure: this.#paused.has(group.id) ? first.lastFailure : null,
        saveFailed: false,
        running,
        pending: own.length - running - stopping,
        players: own.reduce((sum, { players }) => sum + players, 0),
        // Whoever is still on a server that stops counts too, so its places do as well.
        capacity:
          (running + stopping) * group.settings.scaling.playersPerServer,
      };
    });
    const byState: Record<string, number> = {};
    for (const { state } of servers) byState[state] = (byState[state] ?? 0) + 1;
    return {
      ...first.overview,
      playersOnline: this.#world.online().length,
      maxPlayers: this.#settings.settings.maxPlayers,
      maintenance: this.#settings.settings.maintenance,
      serversByState: byState,
      groups,
      recentScaling: this.#scaling.slice(0, RECENT),
    };
  }

  #present(): OnlinePlayerView[] {
    this.#settle();
    return this.#world
      .online()
      .map(({ person, machine }) => ({
        uuid: person.uuid,
        name: person.name,
        session: {
          proxyId: person.proxyId ?? "",
          serverId: machine.view.id,
          permissionGroupId: person.rankId,
          connectedAt: iso(person.connectedAt),
        },
      }))
      .sort((a, b) => a.uuid.localeCompare(b.uuid));
  }

  #machines(groupId: string): Machine[] {
    return this.#world
      .machines()
      .filter(({ view }) => view.groupId === groupId);
  }

  #machine(id: string): Machine {
    return (
      this.#world.machines().find(({ view }) => view.id === id) ??
      gone("server")
    );
  }

  #online(uuid: string): Person {
    const found = this.#world
      .online()
      .find(({ person }) => person.uuid === uuid);
    return found?.person ?? gone("player");
  }

  #move(person: Person, { serverId, groupId }: TransferRequest): void {
    if (serverId) this.#world.move(person, { serverId });
    else if (groupId) this.#world.move(person, { groupId });
  }

  #mayPass(rankId: string): boolean {
    const rank = this.#ranks.find(({ id }) => id === rankId);
    return Object.keys(rank?.settings.permissions ?? {}).some((node) =>
      grants(node, BYPASS),
    );
  }

  #defaultRank(): PermissionGroupView {
    return (
      this.#ranks.find(({ settings }) => settings.defaultGroup) ?? gone("rank")
    );
  }

  #toDefaultRank(person: Person): void {
    person.rankId = this.#defaultRank().id;
    person.rankEndsAt = null;
  }

  /** A rank that becomes the default one takes that from the others. */
  #onlyDefault(id: string, { defaultGroup }: PermissionGroupSettings): void {
    if (!defaultGroup) return;
    for (const other of [...this.#ranks])
      if (other.id !== id && other.settings.defaultGroup)
        replace(this.#ranks, {
          ...other,
          settings: { ...other.settings, defaultGroup: false },
        });
  }

  #addTemplate(
    groupId: string,
    id: string,
    source: TemplateVersionView["source"],
    active: boolean,
  ): void {
    const version = {
      ...first.templateVersion(groupId, id.slice(-4), SAVED_BYTES, source),
      id,
      createdAt: iso(this.#now()),
    };
    const versions = [version, ...(this.#templates.get(groupId) ?? [])].map(
      (each) => (active ? activeOnly(each, id) : each),
    );
    this.#templates.set(
      groupId,
      versions.filter((each, index) => each.active || index <= KEPT_VERSIONS),
    );
  }

  #startJob(
    kind: string,
    payload: Record<string, string>,
    totalSteps: number,
    message: string,
    progress: Progress,
  ): JobView {
    const at = iso(this.#now());
    const job: JobView = {
      id: this.#id("c"),
      kind,
      state: "RUNNING",
      payload,
      completedSteps: 0,
      totalSteps,
      message,
      createdBy: first.OWN_ACTOR,
      createdAt: at,
      startedAt: at,
      finishedAt: null,
    };
    this.#jobs.unshift(job);
    this.#running.set(job.id, progress);
    return job;
  }

  #untilGone(servers: readonly Machine[], message: string): Progress {
    return (now, job) => {
      const left = servers.filter((server) =>
        this.#world.machines().includes(server),
      ).length;
      return left === 0
        ? done(job, now, message)
        : { completedSteps: servers.length - left };
    };
  }

  /** Replaces servers a few at a time: new ones start as the old ones let their players go. */
  #roll(
    kind: string,
    payload: Record<string, string>,
    batch: number,
    wanted: (machine: Machine) => boolean,
  ): JobView {
    this.#settle();
    const old = this.#world.machines().filter(wanted);
    const untilGone = this.#untilGone(old, "Every server was replaced");
    let batchNow: readonly Machine[] = [];
    const isThere = (machine: Machine) =>
      this.#world.machines().includes(machine);
    const job = this.#startJob(
      kind,
      payload,
      old.length,
      "phase 1: replacing servers",
      (now, current) => {
        if (!batchNow.some(isThere)) {
          batchNow = old
            .filter(
              (machine) =>
                isThere(machine) && (isRunning(machine) || isComing(machine)),
            )
            .slice(0, batch);
          for (const machine of batchNow) {
            const group = this.#groups.find(
              ({ id }) => id === machine.view.groupId,
            );
            if (group !== undefined) this.#world.start(group, now);
            this.#world.stop(machine, now);
          }
        }
        return untilGone(now, current);
      },
    );
    this.#replacing.set(job.id, [
      ...new Set(old.map(({ view }) => view.groupId)),
    ]);
    return job;
  }

  #id(kind: string): string {
    this.#made += 1;
    return `0195b1d2-7c4e-7a10-9f3e-0000${kind.padStart(4, "0")}${(0xf000 + this.#made).toString(16)}`;
  }
}

function done(job: JobView, now: number, message: string): Partial<JobView> {
  return {
    state: "SUCCEEDED",
    completedSteps: job.totalSteps,
    message,
    finishedAt: iso(now),
  };
}

/** The players and running servers of a group, or of the network. */
function loadOf(
  { groups, playersOnline }: OverviewView,
  groupId?: string | null,
) {
  const group = groups.find(({ id }) => id === groupId);
  if (groupId)
    return { players: group?.players ?? 0, running: group?.running ?? 0 };
  return {
    players: playersOnline,
    running: groups.reduce((sum, { running }) => sum + running, 0),
  };
}

function runtimeOf({ profileId }: GroupSettings): string {
  return (
    first.runtimeProfiles.find(({ id }) => id === profileId)?.name ?? profileId
  );
}

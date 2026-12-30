import type {
  AuditEntryView,
  DeletedGroupView,
  GroupView,
  JobView,
  LoadHistoryView,
  LoginView,
  MeView,
  NetworkSettingsView,
  NpcView,
  OAuthClientView,
  OnlinePlayerView,
  OverviewView,
  PasskeyView,
  PermissionGroupView,
  PlayerView,
  PortalPlaceView,
  PortalSettings,
  PortalView,
  ProblemView,
  RoleView,
  RuntimeProfileView,
  ScalingLogView,
  ServerView,
  ServerVitalsView,
  StartFailureView,
  TemplateVersionView,
  UserView,
} from "@ogcloud/api-client";
import { MIB } from "../quantity.ts";
import { MINUTE_MS } from "../timing.ts";

// Fixed answers for the screenshots, so pages look the same on every run; everything else comes from orval's mocks. The
// demo starts from them too, counted back from the moment somebody opens it.

/**
 * The moment the screenshots pretend it is (their browser clock is fixed to it); fixtures count back from it. Their test
 * runner reads this file too, where Vite puts in no MODE.
 */
export const MOCK_NOW =
  import.meta.env?.MODE === "demo"
    ? Date.now()
    : Date.parse("2026-11-11T18:40:00Z");
const minutesAgo = (minutes: number) =>
  new Date(MOCK_NOW - minutes * MINUTE_MS).toISOString();

/** The API's permission catalog, in its order (D-0092). */
export const ALL_PERMISSIONS = [
  "overview:read",
  "servers:read",
  "servers:command",
  "groups:read",
  "groups:write",
  "players:read",
  "players:write",
  "moderation:read",
  "moderation:write",
  "moderation:configure",
  "punishments:mute",
  "punishments:kick",
  "punishments:ban",
  "punishments:custom",
  "punishments:lift",
  "punishments:override",
  "network:read",
  "network:write",
  "permissions:read",
  "permissions:write",
  "templates:read",
  "templates:write",
  "npcs:read",
  "npcs:write",
  "portals:read",
  "portals:write",
  "logs:read",
  "users:read",
  "users:write",
  "roles:read",
  "roles:write",
  "oauth-clients:read",
  "oauth-clients:write",
  "privacy:export",
  "privacy:erase",
];

export const me: MeView = {
  id: "0195b1d2-7c4e-7a10-9f3e-2b8d4c6a1e01",
  username: "mira",
  email: "mira@ogwars.example",
  roleId: "owner",
  roleName: "Owner",
  permissions: ALL_PERMISSIONS,
  minecraftLinkMissing: false,
  linkedPlayerUuid: "5f1c2a9e-3b7d-4e8f-a1c2-9d8e7f6a5b4c",
  linkedPlayerName: "mira",
  totpEnabled: true,
};

/** Whoever is signed in, as the API names who did something. */
export const OWN_ACTOR = `user:${me.id}`;

/** Why the paused group is paused. */
export const lastFailure: StartFailureView = {
  at: minutesAgo(17),
  reason: "server exited with 137 (OOMKilled)",
};

export const overview: OverviewView = {
  playersOnline: 1284,
  maxPlayers: 5000,
  maintenance: false,
  eulaAccepted: true,
  serversByState: { RUNNING: 23, STARTING: 1, DRAINING: 1 },
  groups: [
    {
      id: "proxy",
      type: "PROXY",
      maintenance: false,
      crashLoopPaused: false,
      saveFailed: false,
      running: 2,
      pending: 0,
      players: 1284,
      capacity: 2000,
    },
    {
      id: "lobby",
      type: "DYNAMIC",
      maintenance: false,
      crashLoopPaused: false,
      saveFailed: false,
      running: 5,
      pending: 0,
      players: 412,
      capacity: 500,
    },
    {
      id: "bedwars",
      type: "DYNAMIC",
      maintenance: false,
      crashLoopPaused: false,
      saveFailed: false,
      running: 14,
      pending: 1,
      players: 828,
      capacity: 896,
    },
    {
      id: "skywars",
      type: "DYNAMIC",
      maintenance: false,
      crashLoopPaused: true,
      lastFailure,
      saveFailed: false,
      running: 0,
      pending: 0,
      players: 0,
      capacity: 0,
    },
    {
      id: "smp",
      type: "STATIC",
      maintenance: false,
      crashLoopPaused: false,
      saveFailed: true,
      running: 1,
      pending: 0,
      players: 41,
      capacity: 100,
    },
    {
      id: "build",
      type: "STATIC",
      maintenance: true,
      crashLoopPaused: false,
      saveFailed: false,
      running: 1,
      pending: 0,
      players: 3,
      capacity: 20,
    },
  ],
  recentScaling: scaling(),
  problems: [],
};

/** The same groups with none paused, for the picture in the README and on the website. */
export const calmGroups = overview.groups.map(
  ({ lastFailure: _, ...group }) => ({ ...group, crashLoopPaused: false }),
);

/** A network whose backups broke, for the Activity page's screenshots. */
export const problems: ProblemView[] = [
  {
    kind: "HEARTBEATS_STALLED",
    since: minutesAgo(4),
    detail: null,
  },
  {
    kind: "LOG_NOT_ARCHIVED",
    since: minutesAgo(130),
    detail:
      "unexpected failure invoking barman-cloud-wal-archive: exit status 4",
  },
  {
    kind: "TEMPLATES_NOT_BACKED_UP",
    since: minutesAgo(70),
    detail: minutesAgo(130),
  },
];

/** The last six characters of a server's id, which its name ends in; `fleet` counts through [FLEETS]. */
function serverTail(fleet: number, index: number): string {
  return (0x3fa9c1 + fleet * 0x10f3 + index * 0x2b7d)
    .toString(16)
    .padStart(6, "0");
}

function serverId(fleet: number, index: number): string {
  return `0195b1d2-7c4e-7a10-9f3e-2b8d4c${serverTail(fleet, index)}`;
}

function scaling(): ScalingLogView[] {
  const entries: [
    minutes: number,
    ScalingLogView["action"],
    group: string,
    server: string,
    ScalingLogView["reason"],
  ][] = [
    [2, "START", "bedwars", serverId(2, 1), "LOAD"],
    [9, "DRAIN", "lobby", serverId(1, 5), "SCALE_DOWN"],
    [14, "START", "lobby", serverId(1, 4), "MIN_ONLINE"],
    [38, "UNDRAIN", "proxy", serverId(0, 1), "LOAD"],
    // One that is long gone.
    [71, "STOP", "bedwars", serverId(2, 40), "SCALE_DOWN"],
  ];
  return entries.map(([minutes, action, groupId, serverId, reason], index) => ({
    id: `0195b1d2-7c4e-7a10-9f3e-00000000000${index}`,
    occurredAt: minutesAgo(minutes),
    groupId,
    action,
    serverId,
    reason,
  }));
}

const DAY_MINUTES = 24 * 60;
// Counted from the moment the fixtures pretend it is, so that it is early evening whenever somebody looks.
const MINUTES_TO_PEAK = 110;

/** The players and running servers of a group, or of the network. */
export function loadOf(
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

/**
 * A day of players a minute apart: quiet mornings, a peak in the evening, a little jitter. It ends as the network
 * stands, and a group has its share of it.
 */
export function loadHistory(
  groupId?: string | null,
  network: OverviewView = overview,
): LoadHistoryView {
  const [own, whole] = [loadOf(network, groupId), loadOf(network)];
  const points = Array.from({ length: DAY_MINUTES + 1 }, (_, index) => {
    const minutes = DAY_MINUTES - index;
    const at = new Date(MOCK_NOW - minutes * MINUTE_MS).toISOString();
    if (minutes === 0) return { at, ...own };
    const evening = Math.cos(
      ((minutes + MINUTES_TO_PEAK) / DAY_MINUTES) * 2 * Math.PI,
    );
    const jitter = Math.sin(index * 0.37) * 18 + Math.sin(index * 0.051) * 35;
    const players = Math.max(0, 760 + 640 * evening + jitter);
    const running = Math.max(4, players / 56);
    return {
      at,
      players: Math.round((players * own.players) / whole.players),
      running: Math.max(
        Math.min(own.running, 1),
        Math.round((running * own.running) / whole.running),
      ),
    };
  });
  return { points };
}

interface Fleet {
  group: string;
  type: ServerView["groupType"];
  profile: string;
  maxPlayers: number;
  players: readonly number[];
  states?: Partial<Record<number, ServerView["state"]>>;
  games?: readonly ServerView["gameState"][];
}

/** The names the API gives the profiles. */
const RUNTIME_NAMES: Readonly<Record<string, string>> = {
  "paper-26.3": "Paper 26.3",
  "pandaspigot-1.8.8": "PandaSpigot 1.8.8",
  "folia-26.3": "Folia 26.3",
  "fabric-26.3": "Fabric 26.3",
  velocity: "Velocity 4.4.1",
};

const runtimeName = (profileId: string) =>
  RUNTIME_NAMES[profileId] ?? profileId;

const FLEETS: readonly Fleet[] = [
  {
    group: "proxy",
    type: "PROXY",
    profile: "velocity",
    maxPlayers: 1000,
    players: [650, 634],
  },
  {
    group: "lobby",
    type: "DYNAMIC",
    profile: "paper-26.3",
    maxPlayers: 100,
    players: [96, 88, 81, 79, 68, 0],
    states: { 5: "DRAINING" },
  },
  {
    group: "bedwars",
    type: "DYNAMIC",
    profile: "paper-26.3",
    maxPlayers: 64,
    players: [64, 64, 62, 64, 60, 64, 58, 64, 56, 64, 52, 60, 48, 48, 0],
    states: { 14: "STARTING" },
    games: ["INGAME", "INGAME", "LOBBY", "INGAME", "LOBBY", "ENDING"],
  },
  {
    group: "smp",
    type: "STATIC",
    profile: "paper-26.3",
    maxPlayers: 100,
    players: [41],
  },
  {
    group: "build",
    type: "STATIC",
    profile: "pandaspigot-1.8.8",
    maxPlayers: 20,
    players: [3],
  },
];

/** Every seventh server lags a little; proxies have no ticks. */
function vitalsOf(fleet: Fleet, index: number): ServerVitalsView {
  const proxy = fleet.type === "PROXY";
  const lagging = index % 7 === 3;
  return {
    tps: proxy ? null : lagging ? 16.4 : 20 - (index % 3) * 0.1,
    mspt: proxy ? null : lagging ? 61 : 14.2 + index * 1.7,
    memoryUsedBytes: (418 + index * 61) * MIB,
    memoryMaxBytes: 1_348 * MIB,
  };
}

/** The 25 live servers the overview counts, with ids that look like the controller's UUIDv7s. */
export const servers: readonly ServerView[] = FLEETS.flatMap((fleet, f) =>
  fleet.players.map((players, index) => {
    const id = serverId(f, index);
    const state = fleet.states?.[index] ?? "RUNNING";
    const started = state === "STARTING" ? null : minutesAgo(30 + index * 47);
    return {
      id,
      displayName: `${fleet.group}-${serverTail(f, index)}`,
      groupId: fleet.group,
      groupType: fleet.type,
      profileId: fleet.profile,
      runtime: runtimeName(fleet.profile),
      state,
      stateSince: minutesAgo(state === "RUNNING" ? 25 + index * 47 : 1),
      players,
      maxPlayers: fleet.maxPlayers,
      gameState:
        fleet.type === "DYNAMIC"
          ? (fleet.games?.[index % fleet.games.length] ?? "LOBBY")
          : null,
      startedAt: started,
      lastHeartbeatAt: state === "STARTING" ? null : minutesAgo(0.05),
      vitals: state === "STARTING" ? null : vitalsOf(fleet, index),
    };
  }),
);

/** A server by id; unknown ids get the first one, since mocks have no live state to miss. */
export function serverById(id: string): ServerView {
  const found = servers.find((server) => server.id === id) ?? servers[0];
  if (found === undefined) throw new Error("The server fixture is empty");
  return found;
}

const ARTIFACT = (path: string, minutes: number) => ({
  path,
  sha256: "9f2c4e7a1b3d5f60718293a4b5c6d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c4",
  sizeBytes: 4_812_345,
  storedAt: minutesAgo(minutes),
});

// 1536Mi, the catalog's minimum for Paper and Folia (D-0177).
const PAPER_MINIMUM_BYTES = 1_610_612_736;
// 768Mi, Velocity's (D-0282).
const VELOCITY_MINIMUM_BYTES = 805_306_368;

export const runtimeProfiles: RuntimeProfileView[] = [
  {
    id: "paper-26.3",
    name: runtimeName("paper-26.3"),
    platform: "PAPER",
    role: "BACKEND",
    version: "26.3",
    javaVersion: 25,
    minimumMemoryBytes: PAPER_MINIMUM_BYTES,
    artifacts: [
      ARTIFACT("plugins/ogcloud-paper.jar", 300),
      ARTIFACT("plugins/packetevents.jar", 4000),
    ],
  },
  {
    id: "pandaspigot-1.8.8",
    name: runtimeName("pandaspigot-1.8.8"),
    platform: "PANDASPIGOT",
    role: "BACKEND",
    version: "1.8.8",
    javaVersion: 25,
    minimumMemoryBytes: null,
    artifacts: [],
  },
  {
    id: "folia-26.3",
    name: runtimeName("folia-26.3"),
    platform: "FOLIA",
    role: "BACKEND",
    version: "26.3",
    javaVersion: 25,
    minimumMemoryBytes: PAPER_MINIMUM_BYTES,
    artifacts: [
      ARTIFACT("plugins/ogcloud-paper.jar", 300),
      ARTIFACT("plugins/packetevents.jar", 4000),
    ],
  },
  {
    id: "fabric-26.3",
    name: runtimeName("fabric-26.3"),
    platform: "FABRIC",
    role: "BACKEND",
    version: "26.3",
    javaVersion: 25,
    minimumMemoryBytes: null,
    artifacts: [
      ARTIFACT("mods/ogcloud-fabric.jar", 300),
      ARTIFACT("mods/fabric-api.jar", 4000),
      ARTIFACT("mods/fabric-permissions-api.jar", 4000),
    ],
  },
  {
    id: "velocity",
    name: runtimeName("velocity"),
    platform: "VELOCITY",
    role: "PROXY",
    version: "4.4.1",
    javaVersion: 25,
    minimumMemoryBytes: VELOCITY_MINIMUM_BYTES,
    artifacts: [
      ARTIFACT("plugins/ogcloud-velocity.jar", 300),
      ARTIFACT("plugins/ViaVersion.jar", 9000),
      ARTIFACT("plugins/ViaBackwards.jar", 9000),
      ARTIFACT("velocity.toml", 300),
    ],
  },
];

/** The overview's groups with settings a real network might use. */
export const groups: GroupView[] = FLEETS.map((fleet, index) => ({
  id: fleet.group,
  type: fleet.type,
  runtime: runtimeName(fleet.profile),
  version: 3 + index,
  settings: {
    profileId: fleet.profile,
    scaling: {
      minOnline: fleet.type === "DYNAMIC" ? 2 : 1,
      maxInstances:
        fleet.type === "STATIC" ? 1 : fleet.type === "PROXY" ? 4 : 20,
      playersPerServer: fleet.maxPlayers,
      scaleUpThreshold: 0.8,
      scaleDownThreshold: 0.3,
      cooldownSeconds: 60,
    },
    drainTimeoutSeconds: 60,
    maintenance: fleet.group === "build",
    resources: {
      memoryRequest: fleet.type === "PROXY" ? "1Gi" : "2Gi",
      memoryLimit: fleet.type === "PROXY" ? "1Gi" : "2Gi",
      cpuRequest: "1",
      cpuLimit: null,
    },
    jvmFlags: fleet.type === "PROXY" ? "" : "-XX:+UseZGC -XX:+ZGenerational",
    image: null,
    storageSize: fleet.type === "STATIC" ? "10Gi" : null,
  },
})).concat(
  {
    id: "skywars",
    type: "DYNAMIC",
    runtime: runtimeName("paper-26.3"),
    version: 9,
    settings: {
      profileId: "paper-26.3",
      scaling: {
        minOnline: 2,
        maxInstances: 12,
        playersPerServer: 16,
        scaleUpThreshold: 0.75,
        scaleDownThreshold: 0.25,
        cooldownSeconds: 45,
      },
      drainTimeoutSeconds: 30,
      maintenance: false,
      resources: {
        memoryRequest: "2Gi",
        memoryLimit: "2Gi",
        cpuRequest: "1",
        cpuLimit: null,
      },
      jvmFlags: "",
      image: null,
      storageSize: null,
    },
  },
  {
    id: "modded",
    type: "DYNAMIC",
    runtime: runtimeName("fabric-26.3"),
    version: 2,
    settings: {
      profileId: "fabric-26.3",
      scaling: {
        minOnline: 1,
        maxInstances: 4,
        playersPerServer: 20,
        scaleUpThreshold: 0.8,
        scaleDownThreshold: 0.3,
        cooldownSeconds: 60,
      },
      drainTimeoutSeconds: 60,
      maintenance: false,
      resources: {
        memoryRequest: "4Gi",
        memoryLimit: "4Gi",
        cpuRequest: "2",
        cpuLimit: null,
      },
      jvmFlags: "",
      image: null,
      storageSize: null,
    },
  },
);

/** A group by id; unknown ids get the first one. */
export function groupById(id: string): GroupView {
  const found = groups.find((group) => group.id === id) ?? groups[0];
  if (found === undefined) throw new Error("The group fixture is empty");
  return found;
}

/** What was deleted lately: its name, the group it was made like, and how many minutes ago. */
const DELETED: readonly (readonly [string, string, number])[] = [
  ["halloween", "lobby", 190],
  ["murdermystery", "skywars", 560],
  ["summer-build", "build", 1_130],
  ["bedwars-ranked", "bedwars", 1_710],
  ["proxy-test", "proxy", 2_260],
  ["skyblock-beta", "smp", 3_020],
  ["tntrun", "skywars", 3_890],
  ["modded-old", "modded", 4_740],
  ["tournament", "bedwars", 5_610],
  ["hungergames", "skywars", 6_480],
  ["creative", "build", 7_350],
  ["lobby-winter", "lobby", 8_220],
  ["uhc", "skywars", 9_480],
];

export const deletedGroups: DeletedGroupView[] = DELETED.map(
  ([id, like, ago]) => ({
    group: { ...groupById(like), id },
    deletedAt: minutesAgo(ago),
  }),
);

const NAMES = [
  "mira",
  "TestoThorsten",
  "kiwibear",
  "redstoneRita",
  "Nachtfalke",
  "pixelpaul",
  "Lumi_",
  "creeperKarl",
  "sunny_side",
  "B4rt",
  "frostbyte",
  "Malachit",
  "zoe_builds",
  "Hexenmeister",
  "tinyturtle",
  "Orbital",
  "jules",
  "MossyStone",
];
const RANKS = [
  "owner",
  "admin",
  "vip",
  "default",
  "default",
  "default",
  "vip",
  "default",
];
const backends = servers.filter(
  (server) => server.groupType !== "PROXY" && server.state === "RUNNING",
);
const proxies = servers.filter((server) => server.groupType === "PROXY");

/** Players online now, spread over the running servers. */
export const onlinePlayers: OnlinePlayerView[] = NAMES.map((name, index) => ({
  uuid: `5f1c2a9e-3b7d-4e8f-a1c2-9d8e7f6a5b${index.toString(16).padStart(2, "0")}`,
  name,
  session: {
    proxyId: proxies[index % proxies.length]?.id ?? "",
    serverId: backends[(index * 5) % backends.length]?.id ?? null,
    permissionGroupId: RANKS[index % RANKS.length] ?? "default",
    connectedAt: minutesAgo(3 + index * 11),
  },
}));

/** Who is not there: both are banned (`mocks/moderation.ts`). */
const AWAY = [
  { name: "Grimbart", firstSeenDays: 64, lastSeenMinutes: 1_310 },
  { name: "xX_Sniper_Xx", firstSeenDays: 41, lastSeenMinutes: 2_880 },
];

export const knownPlayers: PlayerView[] = [
  ...onlinePlayers.map((player, index) => ({
    uuid: player.uuid,
    name: player.name,
    permissionGroupId: player.session.permissionGroupId,
    rankExpiresAt:
      player.session.permissionGroupId === "vip"
        ? new Date(MOCK_NOW + (index + 3) * 86_400_000).toISOString()
        : null,
    firstSeenAt: minutesAgo(60 * 24 * (20 + index * 9)),
    lastSeenAt: player.session.connectedAt,
    session: player.session,
  })),
  ...AWAY.map(({ name, firstSeenDays, lastSeenMinutes }, index) => ({
    uuid: `5f1c2a9e-3b7d-4e8f-a1c2-9d8e7f6a5c${index.toString(16).padStart(2, "0")}`,
    name,
    permissionGroupId: "default",
    rankExpiresAt: null,
    firstSeenAt: minutesAgo(60 * 24 * firstSeenDays),
    lastSeenAt: minutesAgo(lastSeenMinutes),
    session: null,
  })),
];

/** A player by id; an unknown one gets the first. */
export function playerById(uuid: string): PlayerView {
  const known =
    knownPlayers.find((player) => player.uuid === uuid) ?? knownPlayers[0];
  if (known === undefined) throw new Error("The player fixture is empty");
  return known;
}

export const permissionGroups: PermissionGroupView[] = [
  {
    id: "owner",
    version: 4,
    settings: {
      name: "Owner",
      weight: 1000,
      defaultGroup: false,
      display: {
        chatPrefix: "<gradient:#ff5555:#ffaa00>[Owner]</gradient> ",
        chatSuffix: "",
        nameFormat: "<gold>{name}",
        tabPrefix: "<gradient:#ff5555:#ffaa00>Owner</gradient> ",
      },
      permissions: {
        "*": "Everything",
        "ogcloud.admin.command": "Console commands",
      },
    },
  },
  {
    id: "admin",
    version: 3,
    settings: {
      name: "Admin",
      weight: 500,
      defaultGroup: false,
      display: {
        chatPrefix: "<red>[Admin]</red> ",
        chatSuffix: "",
        nameFormat: "<red>{name}",
        tabPrefix: "<red>Admin ",
      },
      permissions: {
        "ogcloud.admin.server": "Server commands",
        "ogcloud.maintenance.bypass": "Join in maintenance",
      },
    },
  },
  {
    id: "vip",
    version: 2,
    settings: {
      name: "VIP",
      weight: 100,
      defaultGroup: false,
      display: {
        chatPrefix: "<green>[VIP]</green> ",
        chatSuffix: "",
        nameFormat: "<green>{name}",
        tabPrefix: "<green>VIP ",
      },
      permissions: {
        "lobby.fly": "Fly in the lobby",
        "cosmetics.trails": "Particle trails",
      },
    },
  },
  {
    id: "default",
    version: 1,
    settings: {
      name: "Player",
      weight: 0,
      defaultGroup: true,
      display: {
        chatPrefix: "",
        chatSuffix: "",
        nameFormat: "<gray>{name}",
        tabPrefix: "<gray>",
      },
      permissions: {},
    },
  },
];

/** A rank by id; unknown ids get the first one. */
export function permissionGroupById(id: string): PermissionGroupView {
  const found =
    permissionGroups.find((group) => group.id === id) ?? permissionGroups[0];
  if (found === undefined)
    throw new Error("The permission group fixture is empty");
  return found;
}

export const networkSettings: NetworkSettingsView = {
  version: 12,
  eulaAcceptedAt: minutesAgo(60 * 24 * 40),
  settings: {
    maintenance: false,
    motd: "<gradient:#ff8800:#ff3d7f>OgWars Network</gradient> <gray>1.8 to 26.3\n<yellow>Bedwars season 4 is live",
    maintenanceMotd:
      "<red>We are updating the network\n<gray>Back in a few minutes",
    maintenanceVersionName: "<red>Maintenance",
    maxPlayers: 5000,
    defaultGroupId: "lobby",
    routingStrategy: "BALANCED",
    permissionSystemEnabled: true,
    tablistEnabled: true,
    tablistHeader:
      "<gradient:#ff8800:#ff3d7f>OgWars Network</gradient>\n<gray>{server}",
    tablistFooter: "<yellow>{onlinePlayers}<gray> players online",
    maintenanceKickMessage: "<red>The network is in maintenance",
    timeZone: "Europe/Vienna",
    dateFormat: "DAY_MONTH_YEAR_DOTS",
  },
};

/** A template version as the API lists it, by whoever makes versions of that kind; `mark` tells its files' hash apart. */
export const templateVersion = (
  groupId: string,
  mark: string,
  sizeBytes: number,
  source: TemplateVersionView["source"],
): Omit<TemplateVersionView, "id" | "createdAt"> => ({
  sha256:
    `${groupId.length}${mark}c4e7a1b3d5f60718293a4b5c6d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c`.slice(
      0,
      64,
    ),
  sizeBytes,
  source,
  createdBy:
    source === "PUSH" || source === "BACKGROUND"
      ? "system:template-agent"
      : OWN_ACTOR,
  active: false,
});

/** Template versions of a group: the newest pushed by its server, an upload, and an older one. */
export function templatesOf(groupId: string): TemplateVersionView[] {
  const version = (
    n: number,
    minutes: number,
    source: TemplateVersionView["source"],
    active: boolean,
  ) => ({
    ...templateVersion(groupId, `${n}`, 182_000_000 + n * 7_300_000, source),
    id: `0195b1d2-7c4e-7a10-9f3e-00000000${n.toString().padStart(4, "0")}`,
    createdAt: minutesAgo(minutes),
    active,
  });
  if (groupId === importedPack.payload.groupId)
    return [
      { ...version(5, 2, "IMPORT", false), id: importedPack.id },
      version(4, 60 * 24 * 3, "UPLOAD", true),
    ];
  if (groupId === "smp")
    return [
      version(4, 12, "BACKGROUND", true),
      version(3, 60 * 9, "PUSH", false),
      version(2, 60 * 33, "PUSH", false),
      version(1, 60 * 24 * 9, "UPLOAD", false),
    ];
  return [
    version(3, 45, "PUSH", true),
    version(2, 60 * 26, "UPLOAD", false),
    version(1, 60 * 24 * 9, "UPLOAD", false),
  ];
}

const npc = (
  n: number,
  title: string,
  subtitle: string,
  x: number,
  target: string | null,
): NpcView => ({
  id: `0195b1d2-7c4e-7a10-9f3e-0000000a${n.toString().padStart(4, "0")}`,
  settings: {
    groupId: "lobby",
    location: { world: "world", x, y: 64, z: 12.5, yaw: 180, pitch: 0 },
    title,
    subtitle,
    skin: null,
    lookAtPlayers: true,
    leftClick: null,
    rightClick: target === null ? null : { groupId: target },
  },
  version: 0,
});

export const npcs: NpcView[] = [
  npc(1, "<gold><bold>Bedwars", "<gray>{players} playing", -6.5, "bedwars"),
  npc(2, "<aqua><bold>SkyWars", "<gray>{players} playing", 0.5, "skywars"),
  npc(
    3,
    "<gradient:#55ff55:#ffff55>SMP",
    "<gray>Survival, together",
    7.5,
    "smp",
  ),
];

/** An NPC by id; unknown ids get the first one. */
export function npcById(id: string): NpcView {
  const found = npcs.find((candidate) => candidate.id === id) ?? npcs[0];
  if (found === undefined) throw new Error("The NPC fixture is empty");
  return found;
}

const portal = (
  n: number,
  settings: PortalSettings,
  place: PortalPlaceView,
): PortalView => ({
  id: `0195b1d2-7c4e-7a10-9f3e-0000000d${n.toString().padStart(4, "0")}`,
  groupId: "lobby",
  settings,
  place,
  version: 0,
});

export const portals: PortalView[] = [
  portal(
    1,
    { name: "bedwars", targetGroupId: "bedwars", routingStrategy: null },
    {
      kind: "NETHER_X",
      world: "world",
      x: -10,
      y: 65,
      z: 24,
      rows: [
        "...###...",
        ".#######.",
        ".#######.",
        "#########",
        "#########",
        "#########",
        ".#######.",
        ".#######.",
        "...###...",
      ],
    },
  ),
  portal(
    2,
    {
      name: "skywars",
      targetGroupId: "skywars",
      routingStrategy: "MOST_FILLED",
    },
    {
      kind: "END",
      world: "world",
      x: 14,
      y: 63,
      z: 8,
      rows: [".###.", "#####", "#####", "#####", ".###."],
    },
  ),
  portal(
    3,
    { name: "smp", targetGroupId: "smp", routingStrategy: null },
    {
      kind: "NETHER_Z",
      world: "world",
      x: 32,
      y: 65,
      z: -1,
      rows: ["####", "####", "####", "####", "####"],
    },
  ),
];

/** A portal by id; unknown ids get the first one. */
export function portalById(id: string): PortalView {
  const found = portals.find((candidate) => candidate.id === id) ?? portals[0];
  if (found === undefined) throw new Error("The portal fixture is empty");
  return found;
}

const RECORDED: Readonly<Record<string, Record<string, string>>> = {
  "PUT /api/v1/groups/{id}": {
    "scaling.maxInstances": "5 → 10",
    maintenance: "true → false",
  },
  "POST /api/v1/servers": { groupId: "bedwars" },
  "PUT /api/v1/players/{uuid}/rank": {
    permissionGroupId: "vip",
    expiresAt: "never",
  },
  "DELETE /api/v1/npcs/{id}": { name: "Old bedwars" },
  "PUT /api/v1/network": { maxPlayers: "4000 → 5000" },
};

export const auditEntries: AuditEntryView[] = [
  ["PUT /api/v1/groups/{id}", "groups", "bedwars", OWN_ACTOR, 4],
  ["POST /api/v1/servers", "servers", serverId(2, 1), OWN_ACTOR, 12],
  [
    "PUT /api/v1/players/{uuid}/rank",
    "players",
    "5f1c2a9e-3b7d-4e8f-a1c2-9d8e7f6a5b02",
    `player:${onlinePlayers[1]?.uuid}`,
    31,
  ],
  [
    "POST /api/v1/players/{uuid}/transfer",
    "players",
    String(onlinePlayers[1]?.uuid),
    OWN_ACTOR,
    52,
  ],
  [
    "DELETE /api/v1/npcs/{id}",
    "npcs",
    "0195b1d2-7c4e-7a10-9f3e-0000000a0004",
    OWN_ACTOR,
    95,
  ],
  ["PUT /api/v1/network", "network", "", "client:ogcloud-discord-bot", 180],
  [
    "PUT /api/v1/players/{uuid}/rank",
    "players",
    String(onlinePlayers[1]?.uuid),
    OWN_ACTOR,
    1_250,
  ],
  [
    "GET /api/v1/privacy/players/{uuid}",
    "privacy",
    "5f1c2a9e-3b7d-4e8f-a1c2-9d8e7f6a5c00",
    OWN_ACTOR,
    1_300,
  ],
  [
    "POST /api/v1/privacy/players/{uuid}/erasure",
    "privacy",
    "erased-7f0c5e1a",
    OWN_ACTOR,
    2_900,
  ],
].map(([action, targetType, targetId, actor, minutes], index) => ({
  id: `0195b1d2-7c4e-7a10-9f3e-0000000b${index.toString().padStart(4, "0")}`,
  occurredAt: minutesAgo(Number(minutes)),
  actor: String(actor),
  action: String(action),
  targetType: String(targetType),
  targetId: String(targetId),
  metadata: RECORDED[String(action)] ?? {},
}));

/** An import that ended with notes; its version has the job's id (D-0273). */
export const importedPack: JobView = {
  id: "0195b1d2-7c4e-7a10-9f3e-0000000c0005",
  kind: "template.import",
  state: "SUCCEEDED",
  payload: { groupId: "modded", packFormat: "MODRINTH" },
  completedSteps: 148,
  totalSteps: 148,
  message:
    "Vanilla Polished: 148 files imported, make it active to use it. Note: the pack asks for fabric-loader 0.19.4, the server runs 0.20.1",
  createdBy: OWN_ACTOR,
  createdAt: minutesAgo(4),
  startedAt: minutesAgo(4),
  finishedAt: minutesAgo(2),
};

export const jobs: JobView[] = [
  {
    id: "0195b1d2-7c4e-7a10-9f3e-0000000c0006",
    kind: "template.import",
    state: "RUNNING",
    payload: { groupId: "modded", packFormat: "MODRINTH" },
    completedSteps: 61,
    totalSteps: 94,
    message: "Adding mods/lithium-fabric-0.21.2+mc26.3.jar",
    createdBy: OWN_ACTOR,
    createdAt: minutesAgo(1),
    startedAt: minutesAgo(1),
    finishedAt: null,
  },
  importedPack,
  {
    id: "0195b1d2-7c4e-7a10-9f3e-0000000c0001",
    kind: "group.restart",
    state: "RUNNING",
    payload: { groupId: "bedwars", batchSize: "5" },
    completedSteps: 9,
    totalSteps: 15,
    message: "Replacing batch 2 of 3",
    createdBy: OWN_ACTOR,
    createdAt: minutesAgo(6),
    startedAt: minutesAgo(6),
    finishedAt: null,
  },
  {
    id: "0195b1d2-7c4e-7a10-9f3e-0000000c0002",
    kind: "bundle.rollout",
    state: "SUCCEEDED",
    payload: { profileId: "paper-26.3" },
    completedSteps: 21,
    totalSteps: 21,
    message: "servers of paper-26.3 run the new bundle",
    createdBy: OWN_ACTOR,
    createdAt: minutesAgo(300),
    startedAt: minutesAgo(300),
    finishedAt: minutesAgo(281),
  },
  {
    id: "0195b1d2-7c4e-7a10-9f3e-0000000c0003",
    kind: "forwarding.rotate",
    state: "FAILED",
    payload: {},
    completedSteps: 1,
    totalSteps: 4,
    message: "The Secrets Operator did not sync the new token within 5 minutes",
    createdBy: OWN_ACTOR,
    createdAt: minutesAgo(60 * 24 * 3),
    startedAt: minutesAgo(60 * 24 * 3),
    finishedAt: minutesAgo(60 * 24 * 3 - 6),
  },
];

const READ_ONLY = ALL_PERMISSIONS.filter((permission) =>
  permission.endsWith(":read"),
);

export const roles: RoleView[] = [
  {
    id: "owner",
    name: "Owner",
    builtIn: true,
    permissions: ALL_PERMISSIONS,
    version: 1,
  },
  {
    id: "admin",
    name: "Admin",
    builtIn: true,
    permissions: ALL_PERMISSIONS.filter(
      (permission) => !/^(users|roles|oauth-clients|privacy):/.test(permission),
    ),
    version: 1,
  },
  {
    id: "moderator",
    name: "Moderator",
    builtIn: true,
    permissions: [
      "overview:read",
      "servers:read",
      "servers:command",
      "groups:read",
      "permissions:read",
      "players:read",
      "players:write",
      "moderation:read",
      "moderation:write",
      "punishments:mute",
      "punishments:kick",
      "punishments:ban",
      "punishments:custom",
      "punishments:lift",
      "logs:read",
    ],
    version: 1,
  },
  {
    id: "viewer",
    name: "Viewer",
    builtIn: true,
    permissions: READ_ONLY,
    version: 1,
  },
  {
    id: "builder",
    name: "Builder",
    builtIn: false,
    permissions: [
      "overview:read",
      "groups:read",
      "templates:read",
      "templates:write",
      "npcs:read",
      "npcs:write",
    ],
    version: 4,
  },
];

/** How long ago mira signed in, on the account's page and in the list of users alike. */
const SIGNED_IN_MINUTES = 2 * 24 * 60;

const user = (
  index: number,
  username: string,
  roleId: string,
  linkedPlayerName: string | null,
  days: number,
  enabled = true,
): UserView => ({
  id: `0195b1d2-7c4e-7a10-9f3e-0000000d${index.toString().padStart(4, "0")}`,
  username,
  email: `${username}@ogwars.example`,
  roleId,
  roleName: roles.find(({ id }) => id === roleId)?.name ?? roleId,
  enabled,
  linkedPlayerUuid:
    linkedPlayerName === null
      ? null
      : `5f1c2a9e-3b7d-4e8f-a1c2-00000000${index.toString().padStart(4, "0")}`,
  linkedPlayerName,
  createdAt: minutesAgo(days * 24 * 60),
  lastLoginAt: enabled ? minutesAgo(days * 45) : null,
  version: 2,
});

export const users: UserView[] = [
  {
    ...user(0, "mira", "owner", "mira", 214),
    id: me.id,
    lastLoginAt: minutesAgo(SIGNED_IN_MINUTES),
    linkedPlayerUuid: me.linkedPlayerUuid ?? null,
  },
  user(1, "jonas", "admin", "JonasBuilds", 180),
  user(2, "kiwi", "moderator", "kiwibear", 96),
  user(3, "lena", "builder", null, 41),
  user(4, "ops-bot-review", "viewer", null, 12),
  user(5, "tobi", "moderator", "Tobi_04", 230, false),
];

export function userById(id: string): UserView {
  const found = users.find((candidate) => candidate.id === id);
  if (found === undefined) throw new Error(`No fixture user ${id}`);
  return found;
}

export const oauthClients: OAuthClientView[] = [
  {
    clientId: "ogcloud-web",
    name: "Web dashboard",
    scopes: [],
    firstParty: true,
    createdAt: minutesAgo(214 * 24 * 60),
    version: 3,
  },
  {
    clientId: "ogcloud-desktop",
    name: "Desktop app",
    scopes: [],
    firstParty: true,
    createdAt: minutesAgo(214 * 24 * 60),
    version: 3,
  },
  {
    clientId: "ogcloud-grafana",
    name: "Grafana",
    scopes: [],
    firstParty: true,
    createdAt: minutesAgo(214 * 24 * 60),
    version: 3,
  },
  {
    clientId: "oc_2f6b9d1c8e4a",
    name: "Discord bot",
    scopes: ["overview:read", "servers:read", "players:read", "players:write"],
    firstParty: false,
    createdAt: minutesAgo(33 * 24 * 60),
    version: 3,
  },
  {
    clientId: "oc_7a3e5c0b9f12",
    name: "Release pipeline",
    scopes: ["groups:read", "templates:read", "templates:write"],
    firstParty: false,
    createdAt: minutesAgo(9 * 24 * 60),
    version: 3,
  },
];

export const passkeys: PasskeyView[] = [
  {
    id: "mCrA7k1y0bMq",
    label: "MacBook Touch ID",
    createdAt: minutesAgo(120 * 24 * 60),
    lastUsedAt: minutesAgo(3 * 60),
  },
  {
    id: "pX9fW2nE5dTz",
    label: "YubiKey 5C",
    createdAt: minutesAgo(64 * 24 * 60),
    lastUsedAt: minutesAgo(12 * 24 * 60),
  },
];

export const logins: LoginView[] = [
  {
    id: "auth-1",
    clientId: "ogcloud-web",
    signedInAt: minutesAgo(SIGNED_IN_MINUTES),
    lastActiveAt: minutesAgo(1),
    expiresAt: minutesAgo(-30 * 24 * 60),
    current: true,
  },
  {
    id: "auth-2",
    clientId: "ogcloud-desktop",
    signedInAt: minutesAgo(9 * 24 * 60),
    lastActiveAt: minutesAgo(5 * 60),
    expiresAt: minutesAgo(-25 * 24 * 60),
    current: false,
  },
  {
    id: "auth-3",
    clientId: "ogcloud-web",
    signedInAt: minutesAgo(20 * 24 * 60),
    lastActiveAt: minutesAgo(6 * 24 * 60),
    expiresAt: minutesAgo(-24 * 24 * 60),
    current: false,
  },
];

import type {
  AuditEntryView,
  CaseDetailsView,
  CaseView,
  ChatRuleView,
  DeletedGroupView,
  GroupOverview,
  GroupView,
  JobView,
  LoadHistoryView,
  LoginView,
  MeView,
  ModerationSettingsView,
  NetworkSettingsView,
  NpcView,
  OAuthClientView,
  OnlinePlayerView,
  OverviewView,
  PasskeyView,
  PermissionGroupView,
  PlayerNoteView,
  PlayerView,
  PortalView,
  PunishmentTemplateView,
  PunishmentView,
  RoleView,
  RuntimeProfileView,
  ScalingLogView,
  ServerView,
  TemplateVersionView,
  UserView,
} from "@ogcloud/api-client";
import { newGroupSettings } from "./pages/groups/group-defaults.ts";
import { HOUR_MS } from "./timing.ts";

/*
 * What a view renders while its data is on its way (D-0228): typical values in the contract's shapes, drawn as
 * skeletons of their own size. Typed by the generated client, so a contract change that breaks one fails the build.
 */

const AT = "2026-01-01T00:00:00Z";
const ID = "01900000-0000-7000-8000-000000000000";
// The UUID's last group, which placeholder rows number.
const ID_SUFFIX = 12;

/**
 * Copies of a placeholder with distinct ids: lists keyed by id would otherwise keep one copy as a stale row next to the
 * data that replaces them.
 */
export function placeholderRows<T extends { id: string }>(
  row: T,
  count: number,
): T[] {
  return Array.from({ length: count }, (_, index) => ({
    ...row,
    id: row.id.slice(0, -ID_SUFFIX) + String(index).padStart(ID_SUFFIX, "0"),
  }));
}
const USER = `user:${ID}`;
const PROFILE = "paper-26.3";
const RUNTIME = "Paper 26.3";

export const placeholderServer: ServerView = {
  id: ID,
  displayName: "lobby-000000",
  groupId: "lobby",
  groupType: "DYNAMIC",
  profileId: PROFILE,
  runtime: RUNTIME,
  state: "RUNNING",
  stateSince: AT,
  players: 12,
  maxPlayers: 50,
  gameState: "LOBBY",
  startedAt: AT,
  lastHeartbeatAt: AT,
  vitals: {
    tps: 20,
    mspt: 10,
    memoryUsedBytes: 640 * 2 ** 20,
    memoryMaxBytes: 1.5 * 2 ** 30,
  },
};

export const placeholderGroupOverview: GroupOverview = {
  id: "lobby",
  type: "DYNAMIC",
  maintenance: false,
  crashLoopPaused: false,
  saveFailed: false,
  running: 2,
  pending: 0,
  players: 12,
  capacity: 100,
};

export const placeholderGroup: GroupView = {
  id: "lobby",
  type: "DYNAMIC",
  settings: { ...newGroupSettings("DYNAMIC", []), profileId: PROFILE },
  runtime: RUNTIME,
  version: 0,
};

export const placeholderDeletedGroup: DeletedGroupView = {
  group: placeholderGroup,
  deletedAt: AT,
};

export const placeholderPlayer: PlayerView = {
  uuid: ID,
  name: "Steve",
  permissionGroupId: "default",
  rankExpiresAt: null,
  firstSeenAt: AT,
  lastSeenAt: AT,
  session: {
    proxyId: "proxy-000000",
    serverId: "lobby-000000",
    permissionGroupId: "default",
    connectedAt: AT,
  },
};

export const placeholderOnlinePlayer: OnlinePlayerView = {
  uuid: placeholderPlayer.uuid,
  name: placeholderPlayer.name,
  session: {
    proxyId: "proxy-000000",
    serverId: "lobby-000000",
    permissionGroupId: "default",
    connectedAt: AT,
  },
};

export const placeholderPermissionGroup: PermissionGroupView = {
  id: "default",
  settings: {
    name: "Default",
    weight: 0,
    defaultGroup: false,
    display: {
      chatPrefix: "",
      chatSuffix: "",
      nameFormat: "{name}",
      tabPrefix: "",
    },
    permissions: {},
  },
  version: 0,
};

export const placeholderNpc: NpcView = {
  id: ID,
  settings: {
    groupId: "lobby",
    location: { world: "world", x: 0, y: 64, z: 0, yaw: 0, pitch: 0 },
    title: "Lobby",
    subtitle: "",
    skin: null,
    lookAtPlayers: true,
    leftClick: { groupId: "lobby" },
    rightClick: null,
  },
  version: 0,
};

export const placeholderPortal: PortalView = {
  id: ID,
  groupId: "lobby",
  settings: {
    name: "bedwars",
    targetGroupId: "bedwars",
    routingStrategy: null,
  },
  place: {
    kind: "NETHER_X",
    world: "world",
    x: 0,
    y: 64,
    z: 0,
    rows: ["###", "###", "###"],
  },
  version: 0,
};

const MODERATOR = { actor: USER, name: "admin" };

export const placeholderPunishment: PunishmentView = {
  id: ID,
  number: 1000,
  playerUuid: ID,
  playerName: "PlayerName",
  kind: "MUTE",
  reason: "Spam",
  templateId: ID,
  step: 1,
  issuedAt: AT,
  issuedBy: MODERATOR,
  endsAt: "2026-01-02T00:00:00Z",
  liftedAt: null,
  liftedBy: null,
  running: true,
};

export const placeholderPunishmentTemplate: PunishmentTemplateView = {
  id: ID,
  settings: {
    name: "Spam",
    kind: "MUTE",
    message: null,
    steps: [{ durationSeconds: 3_600 }, { durationSeconds: 86_400 }],
  },
  version: 0,
};

export const placeholderChatRule: ChatRuleView = {
  id: ID,
  settings: {
    name: "Swearing",
    enabled: true,
    kind: "WORDS",
    words: ["first", "second", "third"],
    allowedAddresses: [],
    repeatSeconds: null,
    capitalPercent: null,
    capitalLetters: null,
    punishment: null,
  },
  version: 0,
};

export const placeholderNote: PlayerNoteView = {
  id: ID,
  playerUuid: ID,
  text: "Was asked about this before",
  writtenBy: MODERATOR,
  writtenAt: AT,
};

export const placeholderModeration: ModerationSettingsView = {
  settings: {
    muteMessage: "<red>You cannot write",
    kickMessage: "<red>You were kicked",
    banMessage: "<red>You are banned",
    permanentText: "permanent",
    mutedCommands: ["reply"],
    reportReasons: ["Cheating", "Insults", "Spam"],
  },
  version: 0,
};

export const placeholderCase: CaseView = {
  id: ID,
  number: 100,
  playerUuid: ID,
  playerName: "PlayerName",
  state: "TAKEN",
  reports: 2,
  reasons: ["Insults", "Spam"],
  openedAt: AT,
  holder: MODERATOR,
  mine: false,
  takenAt: AT,
  closedAt: null,
  closedBy: null,
  outcome: null,
};

export const placeholderCaseDetails: CaseDetailsView = {
  case: placeholderCase,
  reports: placeholderRows(
    {
      id: ID,
      reporterUuid: ID,
      reporterName: "Reporter",
      reason: "Insults",
      reportedAt: AT,
    },
    2,
  ),
  chat: placeholderRows(
    {
      id: ID,
      serverName: "lobby-000000",
      playerUuid: ID,
      playerName: "PlayerName",
      recipientName: null,
      text: "What somebody wrote",
      saidAt: AT,
    },
    5,
  ),
  chatPending: false,
  files: placeholderRows(
    {
      id: ID,
      name: "Screenshot.png",
      type: "PNG",
      sizeBytes: 0,
      addedBy: MODERATOR,
      addedAt: AT,
    },
    2,
  ),
  fileLimits: { maxSizeBytes: 0, maxFiles: 1 },
  comments: [
    { id: ID, text: "Talked to them", writtenBy: MODERATOR, writtenAt: AT },
  ],
};

export const placeholderScaling: ScalingLogView = {
  id: ID,
  occurredAt: AT,
  groupId: "lobby",
  action: "START",
  serverId: null,
  reason: "MIN_ONLINE",
};

export const placeholderAudit: AuditEntryView = {
  id: ID,
  occurredAt: AT,
  actor: USER,
  action: "PUT /api/v1/groups/{id}",
  targetType: "groups",
  targetId: "lobby",
  metadata: {},
};

export const placeholderJob: JobView = {
  id: ID,
  kind: "group.restart",
  state: "RUNNING",
  payload: { groupId: "lobby" },
  completedSteps: 1,
  totalSteps: 3,
  message: "",
  createdBy: USER,
  createdAt: AT,
  startedAt: AT,
  finishedAt: null,
};

export const placeholderUser: UserView = {
  id: ID,
  username: "admin",
  email: "admin@example.com",
  roleId: "admin",
  roleName: "Admin",
  enabled: true,
  linkedPlayerUuid: null,
  linkedPlayerName: null,
  createdAt: AT,
  lastLoginAt: AT,
  version: 0,
};

export const placeholderRole: RoleView = {
  id: "moderator",
  name: "Moderator",
  builtIn: true,
  permissions: [],
  version: 0,
};

export const placeholderClient: OAuthClientView = {
  clientId: "ogcloud-ci",
  name: "CI pipeline",
  scopes: ["servers:read"],
  firstParty: false,
  createdAt: AT,
  version: 0,
};

export const placeholderTemplate: TemplateVersionView = {
  id: ID,
  sha256: "0".repeat(64),
  sizeBytes: 1_048_576,
  source: "UPLOAD",
  createdBy: USER,
  createdAt: AT,
  active: false,
};

export const placeholderRuntime: RuntimeProfileView = {
  id: PROFILE,
  name: RUNTIME,
  platform: "PAPER",
  role: "BACKEND",
  version: "26.3",
  javaVersion: 25,
  minimumMemoryBytes: null,
  artifacts: [],
};

export const placeholderOverview: OverviewView = {
  playersOnline: 12,
  maxPlayers: 500,
  maintenance: false,
  eulaAccepted: true,
  serversByState: { RUNNING: 2 },
  // Lists keyed by id need distinct ones: React keeps a stale row of a repeated key once the real data arrives.
  groups: [
    placeholderGroupOverview,
    { ...placeholderGroupOverview, id: "proxy" },
  ],
  recentScaling: placeholderRows(placeholderScaling, 2),
  problems: [],
};

export const placeholderNetwork: NetworkSettingsView = {
  settings: {
    maintenance: false,
    motd: "<gray>A Minecraft network",
    maintenanceMotd: "<gray>A Minecraft network",
    maintenanceVersionName: "Maintenance",
    maxPlayers: 500,
    defaultGroupId: "lobby",
    routingStrategy: "LEAST_FILLED",
    permissionSystemEnabled: true,
    tablistEnabled: true,
    tablistHeader: "",
    tablistFooter: "",
    maintenanceKickMessage: "",
    timeZone: "UTC",
    dateFormat: "YEAR_MONTH_DAY",
  },
  eulaAcceptedAt: AT,
  version: 0,
};

export const placeholderLogin: LoginView = {
  id: ID,
  clientId: "ogcloud-web",
  signedInAt: AT,
  lastActiveAt: AT,
  expiresAt: AT,
  current: false,
};

export const placeholderPasskey: PasskeyView = {
  id: ID,
  label: "MacBook",
  createdAt: AT,
  lastUsedAt: AT,
};

export const placeholderMe: MeView = {
  id: ID,
  username: "admin",
  email: "admin@example.com",
  roleId: "admin",
  roleName: "Admin",
  permissions: [],
  minecraftLinkMissing: false,
  linkedPlayerUuid: null,
  linkedPlayerName: null,
  totpEnabled: false,
};

const HISTORY_HOURS = 24;

/** A day of samples ending [now], so every range of a history chart has points to draw as a skeleton. */
export function placeholderHistory(now: number): LoadHistoryView {
  return {
    points: Array.from({ length: HISTORY_HOURS + 1 }, (_, hour) => ({
      at: new Date(now - (HISTORY_HOURS - hour) * HOUR_MS).toISOString(),
      players: 1,
      running: 1,
    })),
  };
}

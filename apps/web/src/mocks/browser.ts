import { faker } from "@faker-js/faker";
import type {
  MeView,
  SignInRulesView,
  TextPreviewRequest,
  TryChatRuleRequest,
} from "@ogcloud/api-client";
import {
  getCaseAssigneesMockHandler,
  getCaseCountsMockHandler,
  getCaseGetMockHandler,
  getCaseListMockHandler,
  getChatRuleAttemptMockHandler,
  getChatRuleGetMockHandler,
  getChatRuleListMockHandler,
  getGroupDeletedMockHandler,
  getGroupGetMockHandler,
  getGroupListMockHandler,
  getImportModrinthMockHandler,
  getJobListMockHandler,
  getLogAuditMockHandler,
  getLogScalingMockHandler,
  getMeGetMockHandler,
  getMeListLoginsMockHandler,
  getMeListPasskeysMockHandler,
  getModerationSettingGetMockHandler,
  getNetworkGetMockHandler,
  getNoteListMockHandler,
  getNpcGetMockHandler,
  getNpcListMockHandler,
  getOauthClientListMockHandler,
  getOgCloudAPIMock,
  getOverviewGetMockHandler,
  getOverviewHistoryMockHandler,
  getPermissionGroupGetMockHandler,
  getPermissionGroupListMockHandler,
  getPlayerGetMockHandler,
  getPlayerKnownMockHandler,
  getPlayerOnlineMockHandler,
  getPortalGetMockHandler,
  getPortalListMockHandler,
  getPunishmentChoicesMockHandler,
  getPunishmentListMockHandler,
  getPunishmentTemplateGetMockHandler,
  getPunishmentTemplateListMockHandler,
  getRoleListMockHandler,
  getRolePermissionsMockHandler,
  getRuntimeListMockHandler,
  getSearchFindMockHandler,
  getSecondAccountListMockHandler,
  getServerGetMockHandler,
  getServerListMockHandler,
  getSetupStatusMockHandler,
  getSignInRuleGetMockHandler,
  getSignInRuleUpdateMockHandler,
  getTemplateListMockHandler,
  getTextPreviewMockHandler,
  getUserGetMockHandler,
  getUserListMockHandler,
} from "@ogcloud/api-client/mocks";
import { http } from "msw";
import { setupWorker } from "msw/browser";
import { drawnScreenshot } from "../demo/screenshots.ts";
import { caseAssignees, caseById, cases, casesBy, countsOf } from "./cases.ts";
import { attemptOf } from "./chat-filter.ts";
import {
  ALL_PERMISSIONS,
  auditEntries,
  calmGroups,
  deletedGroups,
  groupById,
  groups,
  importedPack,
  jobs,
  knownPlayers,
  loadHistory,
  logins,
  me,
  networkSettings,
  npcById,
  npcs,
  oauthClients,
  onlinePlayers,
  overview,
  passkeys,
  permissionGroupById,
  permissionGroups,
  playerById,
  portalById,
  portals,
  problems,
  roles,
  runtimeProfiles,
  serverById,
  servers,
  templatesOf,
  userById,
  users,
} from "./fixtures.ts";
import { settingsWithIcon } from "./icon.ts";
import {
  chatRules,
  choicesFor,
  moderationSettings,
  playerNotes,
  punishments,
  punishmentsBy,
  punishmentTemplates,
  recordById,
  secondAccountsOf,
} from "./moderation.ts";
import { modrinthHandlers } from "./modrinth.ts";
import { searchIn } from "./search.ts";
import { previewOf } from "./text.ts";

// The generated mocks draw from faker; one seed keeps every screenshot run identical.
const SEED = 20261111;

// Kept for the page's lifetime, so switching a sign-in rule shows on the next read.
let signInRules: SignInRulesView = { requireMinecraftLink: false };

/** `?as=` shows the dashboard as others get to see it, a built-in role by its id, for what a role may not do. */
const SEEN_AS: Record<string, Partial<MeView>> = {
  ...Object.fromEntries(
    roles.map(({ id, name, permissions }) => [
      id,
      { roleId: id, roleName: name, permissions },
    ]),
  ),
  helper: {
    roleId: "helper",
    roleName: "Helper",
    permissions: ["servers:read", "players:read"],
  },
  nobody: { roleId: "nobody", roleName: "Nobody", permissions: [] },
  unlinked: { permissions: [], minecraftLinkMissing: true },
};

/** As much of a list as a request asks for. */
function firstPage<T>(
  request: Request,
  find: (query: URLSearchParams) => T[],
): { items: T[]; nextCursor: string | null } {
  const query = new URL(request.url).searchParams;
  const found = find(query);
  const limit = Number(query.get("limit") ?? found.length);
  return {
    items: found.slice(0, limit),
    nextCursor: limit < found.length ? String(limit) : null,
  };
}

export async function startMocks(): Promise<void> {
  faker.seed(SEED);
  const worker = setupWorker(
    getMeGetMockHandler(() => ({
      ...me,
      ...SEEN_AS[new URLSearchParams(window.location.search).get("as") ?? ""],
    })),
    // `?problems` shows a platform in trouble and `?calm` one where everything runs, for the screenshots.
    getOverviewGetMockHandler(() => {
      const search = new URLSearchParams(window.location.search);
      return {
        ...overview,
        ...(search.has("problems") && { problems }),
        ...(search.has("eulaPending") && { eulaAccepted: false }),
        ...(search.has("calm") && { groups: calmGroups }),
      };
    }),
    getOverviewHistoryMockHandler(({ request }) =>
      loadHistory(new URL(request.url).searchParams.get("groupId")),
    ),
    getServerListMockHandler([...servers]),
    getGroupListMockHandler(groups),
    getGroupDeletedMockHandler(deletedGroups),
    getGroupGetMockHandler(({ params }) => groupById(String(params.id))),
    getRuntimeListMockHandler(runtimeProfiles),
    getTemplateListMockHandler(({ params }) =>
      templatesOf(String(params.groupId)),
    ),
    getImportModrinthMockHandler(importedPack),
    ...modrinthHandlers,
    // `?eulaPending` shows a network whose owner has not accepted the EULA yet.
    getNetworkGetMockHandler(() =>
      new URLSearchParams(window.location.search).has("eulaPending")
        ? { ...networkSettings, eulaAcceptedAt: null }
        : settingsWithIcon,
    ),
    getSetupStatusMockHandler({ pending: true }),
    getNpcListMockHandler(npcs),
    getPortalListMockHandler(portals),
    getLogAuditMockHandler(({ request }) => {
      const asked = new URL(request.url).searchParams;
      return {
        items: auditEntries.filter((entry) =>
          (["actor", "action", "targetType", "targetId"] as const).every(
            (field) => !asked.get(field) || entry[field] === asked.get(field),
          ),
        ),
        nextCursor: null,
      };
    }),
    getLogScalingMockHandler({
      items: overview.recentScaling,
      nextCursor: null,
    }),
    getJobListMockHandler({ items: jobs, nextCursor: null }),
    getNpcGetMockHandler(({ params }) => npcById(String(params.id))),
    getPortalGetMockHandler(({ params }) => portalById(String(params.id))),
    getPlayerOnlineMockHandler({ items: onlinePlayers, nextCursor: null }),
    getPlayerKnownMockHandler(({ request }) => {
      // Players are found by the start of their name and by their rank, as the API does.
      const { searchParams } = new URL(request.url);
      const name = searchParams.get("name")?.toLowerCase() ?? "";
      const rank = searchParams.get("permissionGroupId");
      return {
        items: knownPlayers.filter(
          (player) =>
            player.name.toLowerCase().startsWith(name) &&
            (rank === null || player.permissionGroupId === rank),
        ),
        nextCursor: null,
      };
    }),
    getSearchFindMockHandler(({ request }) =>
      searchIn(
        { groups, servers, players: knownPlayers },
        new URL(request.url).searchParams.get("q") ?? "",
      ),
    ),
    getRoleListMockHandler(roles),
    getRolePermissionsMockHandler(ALL_PERMISSIONS),
    getUserListMockHandler({ items: users, nextCursor: null }),
    // Before the user handler, whose /users/{id} would take "sign-in-rules" for an id.
    getSignInRuleGetMockHandler(() => signInRules),
    getSignInRuleUpdateMockHandler(async ({ request }) => {
      signInRules = (await request.json()) as SignInRulesView;
      return signInRules;
    }),
    getUserGetMockHandler(({ params }) => userById(String(params.id))),
    getOauthClientListMockHandler(oauthClients),
    getMeListPasskeysMockHandler(passkeys),
    getMeListLoginsMockHandler(logins),
    getPlayerGetMockHandler(({ params }) => playerById(String(params.uuid))),
    getPunishmentTemplateListMockHandler(punishmentTemplates),
    getPunishmentTemplateGetMockHandler(({ params }) =>
      recordById(punishmentTemplates, params.id),
    ),
    getChatRuleListMockHandler(chatRules),
    getChatRuleGetMockHandler(({ params }) => recordById(chatRules, params.id)),
    getChatRuleAttemptMockHandler(async ({ request }) =>
      attemptOf((await request.json()) as TryChatRuleRequest),
    ),
    getPunishmentListMockHandler(({ request }) =>
      firstPage(request, (query) => punishmentsBy(punishments, query)),
    ),
    getCaseListMockHandler(({ request }) =>
      firstPage(request, (query) => casesBy(cases, query)),
    ),
    // Before the case handler, whose /cases/{id} would take "counts" for an id.
    getCaseCountsMockHandler(countsOf(cases)),
    getCaseAssigneesMockHandler(caseAssignees),
    getCaseGetMockHandler(({ params }) => caseById(String(params.id))),
    // The generated one names no type a browser would show.
    http.get("*/api/v1/case-files/:id", ({ params }) =>
      fetch(drawnScreenshot(String(params.id))),
    ),
    getPunishmentChoicesMockHandler(({ params }) =>
      choicesFor(String(params.uuid), punishmentTemplates, punishments),
    ),
    getModerationSettingGetMockHandler(moderationSettings),
    getSecondAccountListMockHandler(({ params }) =>
      secondAccountsOf(String(params.uuid), punishments),
    ),
    getNoteListMockHandler(({ params }) =>
      playerNotes.filter(({ playerUuid }) => playerUuid === params.uuid),
    ),
    getPermissionGroupListMockHandler(permissionGroups),
    getPermissionGroupGetMockHandler(({ params }) =>
      permissionGroupById(String(params.id)),
    ),
    getTextPreviewMockHandler(async ({ request }) =>
      previewOf((await request.json()) as TextPreviewRequest),
    ),
    getServerGetMockHandler(({ params }) => serverById(String(params.id))),
    ...getOgCloudAPIMock(),
  );
  await worker.start({ quiet: true });
}

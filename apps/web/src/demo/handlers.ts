import type {
  AssignCaseRequest,
  CloseCaseRequest,
  ConsoleCommandRequest,
  CreateCaseCommentRequest,
  CreateChatRuleRequest,
  CreateGroupRequest,
  CreatePermissionGroupRequest,
  CreatePlayerNoteRequest,
  CreatePunishmentTemplateRequest,
  LiftRequest,
  MaintenanceRequest,
  ModrinthImportRequest,
  PromoteRequest,
  PunishRequest,
  RequestServerRequest,
  RestartRequest,
  SetRankRequest,
  ShortenRequest,
  SignInRulesView,
  TextPreviewRequest,
  TransferAllRequest,
  TransferRequest,
  TryChatRuleRequest,
  UpdateChatRuleRequest,
  UpdateGroupRequest,
  UpdateModerationSettingsRequest,
  UpdateNetworkSettingsRequest,
  UpdateNpcRequest,
  UpdatePermissionGroupRequest,
  UpdatePortalRequest,
  UpdatePunishmentTemplateRequest,
} from "@ogcloud/api-client";
import * as api from "@ogcloud/api-client";
import { delay, HttpResponse, http } from "msw";
import { HttpStatus } from "../http.ts";
import { attemptOf } from "../mocks/chat-filter.ts";
import * as first from "../mocks/fixtures.ts";
import { modrinthHandlers } from "../mocks/modrinth.ts";
import { previewOf } from "../mocks/text.ts";
import type { DemoNetwork } from "./network.ts";
import { Refusal } from "./refusal.ts";

/** Long enough that a page is seen to load, as over a good line. */
const ANSWER_MS = 90;
const PAGE = 50;
const REFUSED =
  "This is a demo, so nothing happens here. On a network of your own it works.";
const REFUSED_FILE =
  "The demo takes no files. On a network of your own it works.";

interface Asked<B> {
  /** What the address names: a server, a group, a player … */
  readonly id: string;
  /** What an address names beside that: a note about a player, a comment on a case or a file. */
  readonly note: string;
  readonly query: URLSearchParams;
  readonly body: B;
}

function refusalOf(error: unknown): Response {
  if (!(error instanceof Refusal)) throw error;
  return HttpResponse.json(
    { status: error.status, detail: error.message },
    {
      status: error.status,
      headers: { "Content-Type": "application/problem+json" },
    },
  );
}

function page<T>(items: readonly T[], query: URLSearchParams) {
  const from = Number(query.get("cursor") ?? 0);
  const until = from + Number(query.get("limit") ?? PAGE);
  return {
    items: items.slice(from, until),
    nextCursor: until < items.length ? String(until) : null,
  };
}

/** What the contract calls the id in an address, for the areas where that is not "id"; the audit log names it so. */
const ID_NAMES: Readonly<Record<string, string>> = {
  players: "uuid",
  runtime: "profileId",
};

const actionOf = (method: string, url: string) => {
  const name = url.includes("/templates")
    ? "groupId"
    : (ID_NAMES[url.split("/")[3] ?? ""] ?? "id");
  const beside =
    [
      ["/comments", "comment"],
      ["/files", "file"],
    ].find(([part = ""]) => url.includes(part))?.[1] ?? "id";
  return `${method.toUpperCase()} ${url.replace(":id", `{${name}}`).replace(":note", `{${beside}}`)}`;
};

const named = ({ id, note }: { id?: unknown; note?: unknown }) => ({
  id: String(id ?? ""),
  note: String(note ?? ""),
});

/** One read of the API; the address is the client's own, with ":id" where it names something. */
const reads = (url: string, answer: (asked: Asked<never>) => unknown) =>
  http.get(`*${url}`, async ({ request, params }) => {
    await delay(ANSWER_MS);
    const { searchParams: query } = new URL(request.url);
    try {
      const asked = { ...named(params), query, body: undefined as never };
      return HttpResponse.json(answer(asked) as object);
    } catch (error) {
      return refusalOf(error);
    }
  });

/** One change, which also goes into the audit log, as every change does. */
const changes =
  (network: DemoNetwork) =>
  <B>(
    method: "post" | "put" | "delete",
    url: string,
    apply: (asked: Asked<B>) => unknown,
    noted: (asked: Asked<B>) => Record<string, string> = () => ({}),
  ) =>
    http[method](`*${url}`, async ({ request, params }) => {
      await delay(ANSWER_MS);
      const text = await request.text();
      const asked: Asked<B> = {
        ...named(params),
        query: new URL(request.url).searchParams,
        body: (text === "" ? undefined : JSON.parse(text)) as B,
      };
      try {
        const answer = apply(asked);
        network.record(actionOf(method, url), asked.id, noted(asked));
        return answer === undefined
          ? new HttpResponse(null, { status: 204 })
          : HttpResponse.json(answer as object);
      } catch (error) {
        return refusalOf(error);
      }
    });

/** Punishments, their templates and texts, and notes about players (D-0364). */
function moderationHandlers(
  network: DemoNetwork,
  change: ReturnType<typeof changes>,
) {
  const { moderation } = network;
  return [
    reads(api.getPunishmentListUrl(), ({ query }) =>
      page(moderation.punishments(query), query),
    ),
    reads(api.getPunishmentGetUrl(":id"), ({ id }) =>
      moderation.punishment(id),
    ),
    reads(api.getPunishmentChoicesUrl(":id"), ({ id }) =>
      moderation.choices(id),
    ),
    change<PunishRequest>(
      "post",
      api.getPunishmentCreateUrl(":id"),
      ({ id, body }) => network.punish(id, body),
    ),
    change<LiftRequest>(
      "post",
      api.getPunishmentLiftUrl(":id"),
      ({ id, body }) => moderation.lift(id, body.kind),
      ({ body }) => ({ kind: body.kind }),
    ),
    change<ShortenRequest>(
      "put",
      api.getPunishmentShortenUrl(":id"),
      ({ id, body }) => moderation.shorten(id, body.endsAt),
    ),
    reads(api.getPunishmentTemplateListUrl(), moderation.templates.list),
    reads(api.getPunishmentTemplateGetUrl(":id"), ({ id }) =>
      moderation.templates.get(id),
    ),
    change<CreatePunishmentTemplateRequest>(
      "post",
      api.getPunishmentTemplateCreateUrl(),
      ({ body }) => moderation.templates.create(body.settings),
    ),
    change<UpdatePunishmentTemplateRequest>(
      "put",
      api.getPunishmentTemplateUpdateUrl(":id"),
      ({ id, body }) => moderation.templates.update(id, body.settings),
    ),
    change("delete", api.getPunishmentTemplateDeleteUrl(":id"), ({ id }) =>
      moderation.deleteTemplate(id),
    ),
    reads(api.getChatRuleListUrl(), moderation.chatRules.list),
    reads(api.getChatRuleGetUrl(":id"), ({ id }) =>
      moderation.chatRules.get(id),
    ),
    http.post<never, TryChatRuleRequest>(
      `*${api.getChatRuleAttemptUrl()}`,
      async ({ request }) => HttpResponse.json(attemptOf(await request.json())),
    ),
    change<CreateChatRuleRequest>(
      "post",
      api.getChatRuleCreateUrl(),
      ({ body }) => moderation.chatRules.create(body.settings),
    ),
    change<UpdateChatRuleRequest>(
      "put",
      api.getChatRuleUpdateUrl(":id"),
      ({ id, body }) => moderation.chatRules.update(id, body.settings),
    ),
    change("delete", api.getChatRuleDeleteUrl(":id"), ({ id }) =>
      moderation.chatRules.delete(id),
    ),
    reads(api.getModerationSettingGetUrl(), moderation.settings),
    change<UpdateModerationSettingsRequest>(
      "put",
      api.getModerationSettingUpdateUrl(),
      ({ body }) => moderation.updateSettings(body.settings),
    ),
    reads(api.getSecondAccountListUrl(":id"), ({ id }) =>
      moderation.secondAccounts(id),
    ),
    reads(api.getNoteListUrl(":id"), ({ id }) => moderation.notes(id)),
    change<CreatePlayerNoteRequest>(
      "post",
      api.getNoteCreateUrl(":id"),
      ({ id, body }) => moderation.addNote(id, body.text),
    ),
    change("delete", api.getNoteDeleteUrl(":id", ":note"), ({ note }) =>
      moderation.deleteNote(note),
    ),
  ];
}

/** What players reported each other for, and the work on it (D-0363). */
function caseHandlers(
  network: DemoNetwork,
  change: ReturnType<typeof changes>,
) {
  const { cases } = network;
  return [
    reads(api.getCaseListUrl(), ({ query }) => page(cases.list(query), query)),
    // Before one case, whose address would take "counts" for an id.
    reads(api.getCaseCountsUrl(), cases.counts),
    reads(api.getCaseAssigneesUrl(":id"), cases.assignees),
    reads(api.getCaseGetUrl(":id"), ({ id }) => cases.get(id)),
    change("post", api.getCaseTakeUrl(":id"), ({ id }) => cases.take(id)),
    change("post", api.getCaseReleaseUrl(":id"), ({ id }) => cases.release(id)),
    change<AssignCaseRequest>(
      "post",
      api.getCaseAssignUrl(":id"),
      ({ id, body }) => cases.assign(id, body.assignee),
      ({ body }) => ({ assignee: body.assignee }),
    ),
    change<CloseCaseRequest>(
      "post",
      api.getCaseCloseUrl(":id"),
      ({ id, body }) => cases.close(id, body),
      ({ body }) => ({ outcome: body.outcome }),
    ),
    change<CreateCaseCommentRequest>(
      "post",
      api.getCaseCommentUrl(":id"),
      ({ id, body }) => cases.comment(id, body.text),
    ),
    change(
      "delete",
      api.getCaseDeleteCommentUrl(":id", ":note"),
      ({ id, note }) => cases.deleteComment(id, note),
    ),
    change("delete", api.getCaseDeleteFileUrl(":id", ":note"), ({ id, note }) =>
      cases.deleteFile(id, note),
    ),
    change("delete", api.getCaseDeleteUrl(":id"), ({ id }) =>
      network.deleteCase(id),
    ),
  ];
}

/** The API as the demo has it: reads and the changes it plays along with, and a kind word for everything else. */
export function handlersOf(network: DemoNetwork) {
  const change = changes(network);
  let signInRules: SignInRulesView = { requireMinecraftLink: false };
  return [
    reads(api.getMeGetUrl(), () => first.me),
    reads(api.getMeListPasskeysUrl(), () => first.passkeys),
    reads(api.getMeListLoginsUrl(), () => first.logins),
    reads(api.getSetupStatusUrl(), () => ({ pending: false })),
    reads(api.getOverviewGetUrl(), () => network.overview()),
    reads(api.getOverviewHistoryUrl(), ({ query }) =>
      network.history(query.get("groupId")),
    ),
    reads("/api/v1/search", ({ query }) =>
      network.search(query.get("q") ?? ""),
    ),

    reads(api.getServerListUrl(), ({ query }) =>
      network.servers(query.get("groupId"), query.get("state")),
    ),
    reads(api.getServerGetUrl(":id"), ({ id }) => network.server(id)),
    change<RequestServerRequest>(
      "post",
      api.getServerRequestUrl(),
      ({ body }) => ({ serverId: network.requestServer(body.groupId) }),
      ({ body }) => ({ groupId: body.groupId }),
    ),
    change("post", api.getServerStopUrl(":id"), ({ id }) =>
      network.stopServer(id),
    ),
    change("post", api.getServerKillUrl(":id"), ({ id }) =>
      network.killServer(id),
    ),
    change<TransferAllRequest>(
      "post",
      api.getServerTransferAllUrl(":id"),
      ({ id, body }) => network.transferAll(id, body),
    ),
    change("post", api.getServerPushTemplateUrl(":id"), ({ id }) =>
      network.pushTemplate(id),
    ),
    change<ConsoleCommandRequest>(
      "post",
      api.getCommandRunUrl(),
      () => undefined,
      ({ body }) => ({
        target: `${body.target.toLowerCase()} ${body.id ?? ""}`.trim(),
        command: body.command,
      }),
    ),

    reads(api.getGroupListUrl(), network.groups),
    reads(api.getGroupDeletedUrl(), network.deletedGroups),
    reads(api.getGroupGetUrl(":id"), ({ id }) => network.group(id)),
    reads(api.getTemplateListUrl(":id"), ({ id }) => network.templates(id)),
    change<PromoteRequest>(
      "put",
      api.getTemplatePromoteUrl(":id"),
      ({ id, body }) => network.promote(id, body.versionId),
    ),
    change<ModrinthImportRequest>(
      "post",
      api.getImportModrinthUrl(":id"),
      ({ id, body }) => network.importPack(id, body.versionId),
    ),
    ...[
      api.getTemplateUploadUrl(":id"),
      api.getImportUploadUrl(":id"),
      api.getImportServerPackUrl(":id"),
      "/api/v1/cases/:id/files",
    ].map((url) =>
      http.post(`*${url}`, async () => {
        await delay(ANSWER_MS);
        return refusalOf(new Refusal(HttpStatus.FORBIDDEN, REFUSED_FILE));
      }),
    ),
    change<CreateGroupRequest>("post", api.getGroupCreateUrl(), ({ body }) =>
      network.createGroup(body),
    ),
    change<UpdateGroupRequest>(
      "put",
      api.getGroupUpdateUrl(":id"),
      ({ id, body }) => network.updateGroup(id, body.settings),
    ),
    change<MaintenanceRequest>(
      "put",
      api.getGroupSetMaintenanceUrl(":id"),
      ({ id, body }) => network.setMaintenance(id, body.enabled),
      ({ body }) => ({ maintenance: `${!body.enabled} → ${body.enabled}` }),
    ),
    change("delete", api.getGroupDeleteUrl(":id"), ({ id }) =>
      network.deleteGroup(id),
    ),
    change("post", api.getGroupRestoreUrl(":id"), ({ id }) =>
      network.restoreGroup(id),
    ),
    change<RestartRequest>(
      "post",
      api.getGroupRestartUrl(":id"),
      ({ id, body }) => network.restartGroup(id, body.batchSize ?? 1),
    ),
    change("post", api.getCrashLoopResumeUrl(":id"), ({ id }) =>
      network.resumeGroup(id),
    ),

    reads(api.getPlayerOnlineUrl(), ({ query }) =>
      page(network.online(query.get("name"), query.get("serverId")), query),
    ),
    reads(api.getPlayerKnownUrl(), ({ query }) =>
      page(
        network.players(query.get("name"), query.get("permissionGroupId")),
        query,
      ),
    ),
    reads(api.getPlayerGetUrl(":id"), ({ id }) => network.player(id)),
    change<SetRankRequest>("put", api.getRankSetUrl(":id"), ({ id, body }) =>
      network.setRank(id, body),
    ),
    change<TransferRequest>(
      "post",
      api.getPlayerTransferUrl(":id"),
      ({ id, body }) => network.transfer(id, body),
    ),
    ...moderationHandlers(network, change),
    ...caseHandlers(network, change),

    reads(api.getPermissionGroupListUrl(), network.ranks),
    reads(api.getPermissionGroupGetUrl(":id"), ({ id }) => network.rank(id)),
    change<CreatePermissionGroupRequest>(
      "post",
      api.getPermissionGroupCreateUrl(),
      ({ body }) => network.createRank(body.id, body.settings),
    ),
    change<UpdatePermissionGroupRequest>(
      "put",
      api.getPermissionGroupUpdateUrl(":id"),
      ({ id, body }) => network.updateRank(id, body.settings),
    ),
    change("delete", api.getPermissionGroupDeleteUrl(":id"), ({ id }) =>
      network.deleteRank(id),
    ),

    reads(api.getNetworkGetUrl(), network.settings),
    reads(api.getRuntimeListUrl(), () => first.runtimeProfiles),
    change<UpdateNetworkSettingsRequest>(
      "put",
      api.getNetworkUpdateUrl(),
      ({ body }) => network.updateNetwork(body.settings),
    ),
    change<MaintenanceRequest>(
      "put",
      api.getNetworkSetMaintenanceUrl(),
      ({ body }) =>
        network.updateNetwork({
          ...network.settings().settings,
          maintenance: body.enabled,
        }),
      ({ body }) => ({ maintenance: `${!body.enabled} → ${body.enabled}` }),
    ),
    change<RestartRequest>("post", api.getNetworkRestartUrl(), ({ body }) =>
      network.restartNetwork(body.batchSize ?? 1),
    ),
    change<RestartRequest>(
      "post",
      api.getRuntimeRolloutUrl(":id"),
      ({ id, body }) => network.rollOut(id, body.batchSize ?? 1),
    ),

    reads(api.getNpcListUrl(), ({ query }) =>
      network.npcs(query.get("groupId")),
    ),
    reads(api.getNpcGetUrl(":id"), ({ id }) => network.npc(id)),
    change<UpdateNpcRequest["settings"]>(
      "post",
      api.getNpcCreateUrl(),
      ({ body }) => network.createNpc(body),
    ),
    change<UpdateNpcRequest>(
      "put",
      api.getNpcUpdateUrl(":id"),
      ({ id, body }) => network.updateNpc(id, body.settings),
    ),
    change("delete", api.getNpcDeleteUrl(":id"), ({ id }) =>
      network.deleteNpc(id),
    ),

    reads(api.getPortalListUrl(), ({ query }) =>
      network.portals(query.get("groupId")),
    ),
    reads(api.getPortalGetUrl(":id"), ({ id }) => network.portal(id)),
    change<UpdatePortalRequest>(
      "put",
      api.getPortalUpdateUrl(":id"),
      ({ id, body }) => network.updatePortal(id, body.settings),
    ),
    change("delete", api.getPortalDeleteUrl(":id"), ({ id }) =>
      network.deletePortal(id),
    ),

    reads(api.getLogAuditUrl(), ({ query }) =>
      page(
        network
          .audit()
          .filter((entry) =>
            (["actor", "action", "targetType", "targetId"] as const).every(
              (field) => !query.get(field) || entry[field] === query.get(field),
            ),
          )
          .filter(
            ({ occurredAt }) =>
              occurredAt >= (query.get("from") ?? "") &&
              occurredAt < (query.get("until") ?? "9"),
          ),
        query,
      ),
    ),
    reads(api.getLogScalingUrl(), ({ query }) =>
      page(network.scaling(query.get("groupId")), query),
    ),
    reads(api.getJobListUrl(), ({ query }) => page(network.jobs(), query)),

    // Before a single user, whose address would take "sign-in-rules" for an id.
    reads(api.getSignInRuleGetUrl(), () => signInRules),
    change<SignInRulesView>("put", api.getSignInRuleUpdateUrl(), ({ body }) => {
      signInRules = body;
      return signInRules;
    }),
    reads(api.getUserListUrl(), ({ query }) => page(first.users, query)),
    reads(api.getUserGetUrl(":id"), ({ id }) => network.user(id)),
    reads(api.getRoleListUrl(), () => first.roles),
    reads(api.getRolePermissionsUrl(), () => first.ALL_PERMISSIONS),
    reads(api.getOauthClientListUrl(), () => first.oauthClients),

    http.post<never, TextPreviewRequest>(
      `*${api.getTextPreviewUrl()}`,
      async ({ request }) => {
        const asked = await request.json();
        const { playersOnline, maxPlayers } = network.overview();
        const live = {
          onlinePlayers: playersOnline.toLocaleString("en"),
          maxPlayers: maxPlayers.toLocaleString("en"),
        };
        return HttpResponse.json(
          previewOf({ ...asked, values: { ...live, ...asked.values } }),
        );
      },
    ),
    ...modrinthHandlers,
    http.all("*", async () => {
      await delay(ANSWER_MS);
      return refusalOf(new Refusal(HttpStatus.FORBIDDEN, REFUSED));
    }),
  ];
}

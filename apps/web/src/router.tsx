import {
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
} from "@tanstack/react-router";
import { CALLBACK_PATH, SETUP_PATH } from "./auth.ts";
import { filtersIn } from "./list-filters.ts";
import { AccountPage, accountSearch } from "./pages/account/account-page.tsx";
import {
  ActivityPage,
  activitySearch,
} from "./pages/activity/activity-page.tsx";
import { Callback } from "./pages/callback.tsx";
import { CasePage } from "./pages/cases/case-page.tsx";
import { CASE_FILTERS, CasesPage } from "./pages/cases/cases-page.tsx";
import { ClientPage } from "./pages/clients/client-page.tsx";
import { ClientsPage } from "./pages/clients/clients-page.tsx";
import { GroupCreatePage } from "./pages/groups/group-create-page.tsx";
import { GROUP_ONLY } from "./pages/groups/group-filter.tsx";
import { GroupPage, groupSearch } from "./pages/groups/group-page.tsx";
import { GROUP_FILTERS, GroupsPage } from "./pages/groups/groups-page.tsx";
import { Home } from "./pages/home.tsx";
import { ChatRuleCreatePage } from "./pages/moderation/chat-rule-create-page.tsx";
import { ChatRulePage } from "./pages/moderation/chat-rule-page.tsx";
import {
  ModerationPage,
  moderationSearch,
} from "./pages/moderation/moderation-page.tsx";
import {
  PUNISHMENT_FILTERS,
  PunishmentsPage,
} from "./pages/moderation/punishments-page.tsx";
import { TemplateCreatePage } from "./pages/moderation/template-create-page.tsx";
import { TemplatePage } from "./pages/moderation/template-page.tsx";
import { NetworkPage } from "./pages/network/network-page.tsx";
import { NpcCreatePage } from "./pages/npcs/npc-create-page.tsx";
import { NpcPage } from "./pages/npcs/npc-page.tsx";
import { NpcsPage } from "./pages/npcs/npcs-page.tsx";
import { PermissionGroupPage } from "./pages/permissions/permission-group-page.tsx";
import { PermissionGroupsPage } from "./pages/permissions/permission-groups-page.tsx";
import { PlayerPage } from "./pages/players/player-page.tsx";
import { PLAYER_FILTERS, PlayersPage } from "./pages/players/players-page.tsx";
import { PortalPage } from "./pages/portals/portal-page.tsx";
import { PortalsPage } from "./pages/portals/portals-page.tsx";
import { PrivacyPage } from "./pages/privacy/privacy-page.tsx";
import { RolePage } from "./pages/roles/role-page.tsx";
import { RolesPage } from "./pages/roles/roles-page.tsx";
import { ServerPage } from "./pages/servers/server-page.tsx";
import { SERVER_FILTERS, ServersPage } from "./pages/servers/servers-page.tsx";
import { SetupPage, WELCOME_PATH } from "./pages/setup/setup-page.tsx";
import { WelcomePage } from "./pages/setup/welcome-page.tsx";
import { UserPage } from "./pages/users/user-page.tsx";
import { USER_FILTERS, UsersPage } from "./pages/users/users-page.tsx";
import { AppShell } from "./shell/app-shell.tsx";
import { Broken, NotFound } from "./shell/no-page.tsx";

const root = createRootRoute({ component: Outlet });

const callback = createRoute({
  getParentRoute: () => root,
  path: CALLBACK_PATH,
  component: Callback,
});

// Every page behind sign-in shares the shell.
const app = createRoute({
  getParentRoute: () => root,
  id: "app",
  component: AppShell,
});

const overview = createRoute({
  getParentRoute: () => app,
  path: "/",
  component: Home,
});
const servers = createRoute({
  getParentRoute: () => app,
  path: "/servers",
  validateSearch: (search) => filtersIn(SERVER_FILTERS, search),
  component: ServersPage,
});
const server = createRoute({
  getParentRoute: () => app,
  path: "/servers/$serverId",
  component: ServerPage,
});
const groups = createRoute({
  getParentRoute: () => app,
  path: "/groups",
  validateSearch: (search) => filtersIn(GROUP_FILTERS, search),
  component: GroupsPage,
});
const groupCreate = createRoute({
  getParentRoute: () => app,
  path: "/groups/new",
  component: GroupCreatePage,
});
const group = createRoute({
  getParentRoute: () => app,
  path: "/groups/$groupId",
  validateSearch: groupSearch,
  component: GroupPage,
});
const players = createRoute({
  getParentRoute: () => app,
  path: "/players",
  validateSearch: (search) => filtersIn(PLAYER_FILTERS, search),
  component: PlayersPage,
});
const player = createRoute({
  getParentRoute: () => app,
  path: "/players/$playerId",
  component: PlayerPage,
});
const permissions = createRoute({
  getParentRoute: () => app,
  path: "/permissions",
  component: PermissionGroupsPage,
});
const permissionGroup = createRoute({
  getParentRoute: () => app,
  path: "/permissions/$permissionGroupId",
  component: PermissionGroupPage,
});
const network = createRoute({
  getParentRoute: () => app,
  path: "/network",
  component: NetworkPage,
});
const npcs = createRoute({
  getParentRoute: () => app,
  path: "/npcs",
  validateSearch: (search) => filtersIn(GROUP_ONLY, search),
  component: NpcsPage,
});
const npcCreate = createRoute({
  getParentRoute: () => app,
  path: "/npcs/new",
  component: NpcCreatePage,
});
const npc = createRoute({
  getParentRoute: () => app,
  path: "/npcs/$npcId",
  component: NpcPage,
});
const portals = createRoute({
  getParentRoute: () => app,
  path: "/portals",
  validateSearch: (search) => filtersIn(GROUP_ONLY, search),
  component: PortalsPage,
});
const portal = createRoute({
  getParentRoute: () => app,
  path: "/portals/$portalId",
  component: PortalPage,
});
const activity = createRoute({
  getParentRoute: () => app,
  path: "/activity",
  validateSearch: activitySearch,
  component: ActivityPage,
});
const cases = createRoute({
  getParentRoute: () => app,
  path: "/cases",
  validateSearch: (search) => filtersIn(CASE_FILTERS, search),
  component: CasesPage,
});
const caseDetail = createRoute({
  getParentRoute: () => app,
  path: "/cases/$caseId",
  component: CasePage,
});
const punishments = createRoute({
  getParentRoute: () => app,
  path: "/punishments",
  validateSearch: (search) => filtersIn(PUNISHMENT_FILTERS, search),
  component: PunishmentsPage,
});
const moderation = createRoute({
  getParentRoute: () => app,
  path: "/moderation",
  validateSearch: moderationSearch,
  component: ModerationPage,
});
const templateCreate = createRoute({
  getParentRoute: () => app,
  path: "/moderation/templates/new",
  component: TemplateCreatePage,
});
const template = createRoute({
  getParentRoute: () => app,
  path: "/moderation/templates/$templateId",
  component: TemplatePage,
});
const ruleCreate = createRoute({
  getParentRoute: () => app,
  path: "/moderation/rules/new",
  component: ChatRuleCreatePage,
});
const rule = createRoute({
  getParentRoute: () => app,
  path: "/moderation/rules/$ruleId",
  component: ChatRulePage,
});
const users = createRoute({
  getParentRoute: () => app,
  path: "/users",
  validateSearch: (search) => filtersIn(USER_FILTERS, search),
  component: UsersPage,
});
const user = createRoute({
  getParentRoute: () => app,
  path: "/users/$userId",
  component: UserPage,
});
const roles = createRoute({
  getParentRoute: () => app,
  path: "/roles",
  component: RolesPage,
});
const role = createRoute({
  getParentRoute: () => app,
  path: "/roles/$roleId",
  component: RolePage,
});
const clients = createRoute({
  getParentRoute: () => app,
  path: "/clients",
  component: ClientsPage,
});
const client = createRoute({
  getParentRoute: () => app,
  path: "/clients/$clientId",
  component: ClientPage,
});
const privacy = createRoute({
  getParentRoute: () => app,
  path: "/privacy",
  component: PrivacyPage,
});
const account = createRoute({
  getParentRoute: () => app,
  path: "/account",
  validateSearch: accountSearch,
  component: AccountPage,
});
// Every other address, so whoever is signed in keeps the sidebar.
const unknown = createRoute({
  getParentRoute: () => app,
  path: "$",
  component: NotFound,
});

const setup = createRoute({
  getParentRoute: () => root,
  path: SETUP_PATH,
  component: SetupPage,
});
const welcome = createRoute({
  getParentRoute: () => root,
  path: WELCOME_PATH,
  component: WelcomePage,
});

const routeTree = root.addChildren([
  callback,
  setup,
  welcome,
  app.addChildren([
    overview,
    servers,
    server,
    groups,
    groupCreate,
    group,
    players,
    player,
    permissions,
    permissionGroup,
    network,
    npcs,
    npcCreate,
    npc,
    portals,
    portal,
    activity,
    cases,
    caseDetail,
    punishments,
    moderation,
    templateCreate,
    template,
    ruleCreate,
    rule,
    users,
    user,
    roles,
    role,
    clients,
    client,
    privacy,
    account,
    unknown,
  ]),
]);

export const router = createRouter({
  routeTree,
  defaultErrorComponent: Broken,
});

declare module "@tanstack/react-router" {
  interface Register {
    router: typeof router;
  }
}

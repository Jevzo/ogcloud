import {
  Activity,
  Bot,
  DoorOpen,
  Flag,
  Gavel,
  Globe,
  KeyRound,
  Layers,
  LayoutDashboard,
  Lock,
  type LucideIcon,
  Plug,
  ScrollText,
  Server,
  Shield,
  UserCog,
  UserRound,
  Users,
} from "lucide-react";

export type NavLabel =
  | "overview"
  | "servers"
  | "groups"
  | "players"
  | "permissions"
  | "network"
  | "npcs"
  | "portals"
  | "activity"
  | "cases"
  | "punishments"
  | "moderation"
  | "users"
  | "roles"
  | "clients"
  | "privacy"
  | "account";

export type NavPath =
  | "/"
  | "/servers"
  | "/groups"
  | "/players"
  | "/permissions"
  | "/network"
  | "/npcs"
  | "/portals"
  | "/activity"
  | "/cases"
  | "/punishments"
  | "/moderation"
  | "/users"
  | "/roles"
  | "/clients"
  | "/privacy"
  | "/account";

/** Where the chat rules are listed, which have a tab instead of a page of their own. */
export const CHAT_RULE_LIST = {
  to: "/moderation",
  search: { section: "rules" },
} as const;
const CHAT_RULE_PAGES = "/moderation/rules/";

/** Where the way back from a page leads that was not reached from its list, such as over a link. */
export const listSearchOf = (pathname: string) =>
  pathname.startsWith(CHAT_RULE_PAGES) ? CHAT_RULE_LIST.search : {};

/** The Activity page's tabs; a link can open the page on one. */
export const ACTIVITY_SECTIONS = [
  "audit",
  "scaling",
  "jobs",
  "alerts",
] as const;
export type ActivitySection = (typeof ACTIVITY_SECTIONS)[number];

export interface NavItem {
  path: NavPath;
  label: NavLabel;
  icon: LucideIcon;
  /** The API permissions that open the page, any one of them (D-0092); none where everybody signed in may. */
  permissions: readonly string[];
  /** What its pages for something new need as well. */
  create?: string;
}

export const PRIMARY_NAV: readonly NavItem[] = [
  {
    path: "/",
    label: "overview",
    icon: LayoutDashboard,
    permissions: ["overview:read"],
  },
  {
    path: "/servers",
    label: "servers",
    icon: Server,
    permissions: ["servers:read"],
  },
  {
    path: "/groups",
    label: "groups",
    icon: Layers,
    permissions: ["groups:read"],
    create: "groups:write",
  },
  {
    path: "/players",
    label: "players",
    icon: Users,
    permissions: ["players:read"],
  },
  {
    path: "/permissions",
    label: "permissions",
    icon: Shield,
    permissions: ["permissions:read"],
  },
  {
    path: "/network",
    label: "network",
    icon: Globe,
    permissions: ["network:read"],
  },
  {
    path: "/npcs",
    label: "npcs",
    icon: Bot,
    permissions: ["npcs:read"],
    create: "npcs:write",
  },
  {
    path: "/portals",
    label: "portals",
    icon: DoorOpen,
    permissions: ["portals:read"],
  },
  {
    path: "/activity",
    label: "activity",
    icon: Activity,
    permissions: ["logs:read"],
  },
];

export const MODERATION_NAV: readonly NavItem[] = [
  {
    path: "/cases",
    label: "cases",
    icon: Flag,
    permissions: ["moderation:read"],
  },
  {
    path: "/punishments",
    label: "punishments",
    icon: Gavel,
    permissions: ["moderation:read"],
  },
  {
    path: "/moderation",
    label: "moderation",
    icon: ScrollText,
    permissions: ["moderation:read"],
    create: "moderation:configure",
  },
];

export const ADMIN_NAV: readonly NavItem[] = [
  {
    path: "/users",
    label: "users",
    icon: UserCog,
    permissions: ["users:read"],
  },
  {
    path: "/roles",
    label: "roles",
    icon: KeyRound,
    permissions: ["roles:read"],
  },
  {
    path: "/clients",
    label: "clients",
    icon: Plug,
    permissions: ["oauth-clients:read"],
  },
  {
    path: "/privacy",
    label: "privacy",
    icon: Lock,
    permissions: ["privacy:export", "privacy:erase"],
  },
];

// The sidebar has it in the menu at its foot; ⌘K lists it with the others.
const ACCOUNT: NavItem = {
  path: "/account",
  label: "account",
  icon: UserRound,
  permissions: [],
};

export const ALL_NAV: readonly NavItem[] = [
  ...PRIMARY_NAV,
  ...MODERATION_NAV,
  ...ADMIN_NAV,
  ACCOUNT,
];

/** Opens every primary page, so the sidebar's skeleton shows their items while the profile loads. */
export const PRIMARY_PERMISSIONS: readonly string[] = PRIMARY_NAV.flatMap(
  (item) => item.permissions,
);

/** The navigation item a path belongs to, such as Servers for a server's page. */
export function navItemOf(pathname: string): NavItem | undefined {
  return ALL_NAV.find((item) =>
    item.path === "/"
      ? pathname === "/"
      : `${pathname}/`.startsWith(`${item.path}/`),
  );
}

const CREATE_PAGE = "/new";

/** What the page at a path asks for and somebody lacks, any one of it enough; undefined where they may open it. */
export function missingFor(
  pathname: string,
  permissions: readonly string[],
): readonly string[] | undefined {
  const item = navItemOf(pathname);
  // The start sends whoever may not read the overview on to the first page they may open.
  if (item === undefined || item.path === "/") return undefined;
  if (!opens(item, permissions)) return item.permissions;
  const create = pathname.endsWith(CREATE_PAGE) ? item.create : undefined;
  return create === undefined || permissions.includes(create)
    ? undefined
    : [create];
}

const opens = (item: NavItem, permissions: readonly string[]) =>
  item.permissions.length === 0 ||
  item.permissions.some((permission) => permissions.includes(permission));

/** The first page somebody may open, which is where signing in leads them. */
export function firstPageFor(permissions: readonly string[]): NavItem {
  return ALL_NAV.find((item) => opens(item, permissions)) ?? ACCOUNT;
}

export function allowed(
  items: readonly NavItem[],
  permissions: readonly string[],
): NavItem[] {
  return items.filter((item) => opens(item, permissions));
}

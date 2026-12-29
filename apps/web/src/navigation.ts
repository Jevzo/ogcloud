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
  | "privacy";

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
  | "/privacy";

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
  /** The API permissions that open the page, any one of them (D-0092); the item is hidden without one. */
  permissions: readonly string[];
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
  { path: "/npcs", label: "npcs", icon: Bot, permissions: ["npcs:read"] },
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

export const ALL_NAV: readonly NavItem[] = [
  ...PRIMARY_NAV,
  ...MODERATION_NAV,
  ...ADMIN_NAV,
];

/** Opens every primary page, so the sidebar's skeleton shows their items while the profile loads. */
export const PRIMARY_PERMISSIONS: readonly string[] = PRIMARY_NAV.flatMap(
  (item) => item.permissions,
);

/** The navigation item a path belongs to, such as Servers for a server's page. */
export function navItemOf(pathname: string): NavItem | undefined {
  return ALL_NAV.find((item) =>
    item.path === "/" ? pathname === "/" : pathname.startsWith(item.path),
  );
}

export function allowed(
  items: readonly NavItem[],
  permissions: readonly string[],
): NavItem[] {
  return items.filter((item) =>
    item.permissions.some((permission) => permissions.includes(permission)),
  );
}

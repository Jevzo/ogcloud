import type { TFunction } from "i18next";

// The API's permissions (D-0092) in words: by area and action, "groups:read" is "Groups: View".

/** The catalog's areas and actions with labels; anything newer shows as the API names it. */
export const AREAS = [
  "overview",
  "servers",
  "groups",
  "players",
  "moderation",
  "punishments",
  "network",
  "permissions",
  "templates",
  "npcs",
  "portals",
  "logs",
  "users",
  "roles",
  "oauth-clients",
  "privacy",
] as const;
const ACTIONS = [
  "read",
  "write",
  "configure",
  "command",
  "mute",
  "kick",
  "ban",
  "custom",
  "lift",
  "override",
  "export",
  "erase",
] as const;

const isArea = (area: string): area is (typeof AREAS)[number] =>
  (AREAS as readonly string[]).includes(area);
const isAction = (action: string): action is (typeof ACTIONS)[number] =>
  (ACTIONS as readonly string[]).includes(action);

const partsOf = (permission: string): [area: string, action: string] => {
  const [area = permission, action = ""] = permission.split(":");
  return [area, action];
};

export function areaName(area: string, t: TFunction<"web">): string {
  return isArea(area) ? t(`access.areas.${area}.name`) : area;
}

/** What an area's permissions are about; none for one this dashboard does not know yet. */
export function areaDescription(
  area: string,
  t: TFunction<"web">,
): string | undefined {
  return isArea(area) ? t(`access.areas.${area}.description`) : undefined;
}

export function actionName(action: string, t: TFunction<"web">): string {
  return isAction(action) ? t(`access.actions.${action}`) : action;
}

/** A permission by name, "Users: View"; one this dashboard does not know stays as the API names it. */
export function rightName(permission: string, t: TFunction<"web">): string {
  const [area, action] = partsOf(permission);
  return isArea(area) && isAction(action)
    ? t("access.right", {
        area: areaName(area, t),
        action: actionName(action, t),
      })
    : permission;
}

/** The catalog by area, in the order the API lists it: `servers:read` is the servers area's read action. */
export function areasOf(catalog: readonly string[]): [string, string[]][] {
  const areas = new Map<string, string[]>();
  for (const permission of catalog) {
    const [area, action] = partsOf(permission);
    areas.set(area, [...(areas.get(area) ?? []), action]);
  }
  return [...areas];
}

/** Permissions someone holds, by area, in the catalog's order of areas and actions: for showing, not picking. */
export function heldAreas(
  permissions: readonly string[],
): [string, string[]][] {
  const rank = (order: readonly string[], item: string) => {
    const index = order.indexOf(item);
    return index === -1 ? order.length : index;
  };
  const sorted = [...permissions].sort((a, b) => {
    const [areaA, actionA] = partsOf(a);
    const [areaB, actionB] = partsOf(b);
    return (
      rank(AREAS, areaA) - rank(AREAS, areaB) ||
      rank(ACTIONS, actionA) - rank(ACTIONS, actionB)
    );
  });
  return areasOf(sorted);
}

interface Need {
  /** What somebody holds: a permission, or any of an area. */
  holding: string;
  /** One of these has to come with it, or the dashboard offers no way to use it. */
  oneOf: readonly string[];
  /** Some of what it allows works without them. */
  partly?: true;
}

// Templates stand on the groups' pages, punishing starts from a player or a case, and most forms choose a group.
const NEEDS: readonly Need[] = [
  { holding: "servers:command", oneOf: ["groups:read"], partly: true },
  { holding: "groups:write", oneOf: ["network:read"], partly: true },
  { holding: "players:write", oneOf: ["groups:read", "servers:read"] },
  { holding: "punishments", oneOf: ["players:read", "moderation:read"] },
  { holding: "permissions:write", oneOf: ["players:read"], partly: true },
  { holding: "templates", oneOf: ["groups:read"] },
  { holding: "npcs:write", oneOf: ["groups:read"] },
  { holding: "portals:write", oneOf: ["groups:read"] },
  { holding: "privacy", oneOf: ["players:read", "users:read"] },
];

/** What an area's held permissions still lack to be of use, such as Groups: View for whoever may change templates. */
export function missingBeside(
  area: string,
  held: ReadonlySet<string>,
): Need | undefined {
  const holds = (what: string) =>
    [...held].some(
      (permission) => permission === what || partsOf(permission)[0] === what,
    );
  return NEEDS.find(
    ({ holding, oneOf }) =>
      partsOf(holding)[0] === area &&
      holds(holding) &&
      !oneOf.some((permission) => held.has(permission)),
  );
}

// Every change to them asks for an owner, whatever the role holds (D-0094, D-0108).
const OWNERS_ONLY: readonly string[] = ["roles:write", "oauth-clients:write"];

/** What a role or a client can be given: all but what does nothing for whoever is no owner, unless it holds that. */
export function offeredRights(
  catalog: readonly string[],
  held: ReadonlySet<string>,
): string[] {
  return catalog.filter(
    (permission) => !OWNERS_ONLY.includes(permission) || held.has(permission),
  );
}

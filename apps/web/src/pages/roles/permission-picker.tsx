import { useRolePermissions } from "@ogcloud/api-client/react";
import { Card, Checkbox, cn, type FieldControl, Loading } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { loadFailure } from "../../errors.ts";
import { LoadFailed } from "../../load-failed.tsx";
import { useCan } from "../../permissions.ts";

// The catalog's areas and actions with labels (D-0092); anything newer shows as the API names it.
const AREAS = [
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
const READ = "read";
const PLACEHOLDER_CATALOG = AREAS.flatMap((area) => [
  `${area}:read`,
  `${area}:write`,
]);
// The column of what most areas have, so the boxes line up down the list: seeing first, then acting on it. The rest fills
// both columns.
const COLUMN: Record<string, string> = {
  read: "col-start-1",
  export: "col-start-1",
  write: "col-start-2",
  configure: "col-start-2",
  command: "col-start-2",
  erase: "col-start-2",
};

type Area = (typeof AREAS)[number];
type Action = (typeof ACTIONS)[number];

export const isArea = (area: string): area is Area =>
  (AREAS as readonly string[]).includes(area);
export const isAction = (action: string): action is Action =>
  (ACTIONS as readonly string[]).includes(action);

/** The catalog by area, in the order the API lists it: `servers:read` is the servers area's read action. */
function areasOf(catalog: readonly string[]): [string, string[]][] {
  const areas = new Map<string, string[]>();
  for (const permission of catalog) {
    const [area = permission, action = ""] = permission.split(":");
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
    const [areaA = a, actionA = ""] = a.split(":");
    const [areaB = b, actionB = ""] = b.split(":");
    return (
      rank(AREAS, areaA) - rank(AREAS, areaB) ||
      rank(ACTIONS, actionA) - rank(ACTIONS, actionB)
    );
  });
  return areasOf(sorted);
}

interface PermissionPickerProps extends Partial<FieldControl> {
  value: readonly string[];
  onChange: (value: string[]) => void;
  disabled?: boolean;
}

/**
 * Picks API permissions area by area. Any other action in an area also lets it be viewed, and taking the view away
 * takes the rest of that area with it.
 */
export function PermissionPicker({
  value,
  onChange,
  disabled = false,
  ...control
}: PermissionPickerProps) {
  const { t } = useTranslation("web");
  // Every permission the API knows, in its order; a role that may not read them sees only those held.
  const canRead = useCan("roles:read");
  const known = useRolePermissions({ query: { enabled: canRead } });
  const failure = loadFailure(known, t);
  const catalog = canRead ? (known.data?.data ?? PLACEHOLDER_CATALOG) : value;
  const held = new Set(value);
  if (known.data === undefined && failure !== undefined)
    return <LoadFailed failure={failure} />;

  const toggle = (area: string, action: string, on: boolean) => {
    const next = new Set(held);
    const read = `${area}:${READ}`;
    if (on) {
      next.add(`${area}:${action}`);
      if (action !== READ && catalog.includes(read)) next.add(read);
    } else if (action === READ) {
      for (const permission of catalog) {
        if (permission.startsWith(`${area}:`)) next.delete(permission);
      }
    } else {
      next.delete(`${area}:${action}`);
    }
    // Alphabetical, as the API sends them: another order would count as a change.
    onChange([...next].sort());
  };

  return (
    <Loading when={canRead && known.data === undefined}>
      <fieldset
        {...control}
        // Only a refused form moves here, to show what is missing.
        tabIndex={-1}
        aria-label={t("access.title")}
        className="m-0 flex min-w-0 flex-col border-0 p-0"
      >
        {(canRead ? areasOf(catalog) : heldAreas(catalog)).map(
          ([area, actions]) => (
            <div
              key={area}
              className="grid grid-cols-[minmax(0,1fr)_--spacing(24)_--spacing(30)] items-start gap-x-4 border-border-subtle border-t py-2.5 first:border-t-0 first:pt-0"
            >
              <div className="min-w-0">
                <div className="font-label">
                  {isArea(area) ? t(`access.areas.${area}.name`) : area}
                </div>
                {isArea(area) ? (
                  <div className="text-meta text-text-3">
                    {t(`access.areas.${area}.description`)}
                  </div>
                ) : null}
              </div>
              <div className="col-span-2 grid grid-cols-subgrid gap-y-1.5">
                {actions.map((action) => (
                  <Checkbox
                    key={action}
                    className={cn("pt-0.5", COLUMN[action])}
                    label={
                      isAction(action) ? t(`access.actions.${action}`) : action
                    }
                    checked={held.has(`${area}:${action}`)}
                    disabled={disabled}
                    onCheckedChange={(on) => toggle(area, action, on === true)}
                  />
                ))}
              </div>
            </div>
          ),
        )}
      </fieldset>
    </Loading>
  );
}

/** A role's or a client's permissions on its page. */
export function PermissionsCard(props: PermissionPickerProps) {
  const { t } = useTranslation("web");
  return (
    <Card title={t("access.title")}>
      <PermissionPicker {...props} />
    </Card>
  );
}

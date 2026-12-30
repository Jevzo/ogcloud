import { useRolePermissions } from "@ogcloud/api-client/react";
import {
  Button,
  Card,
  Checkbox,
  cn,
  type FieldControl,
  Loading,
} from "@ogcloud/ui";
import { Plus, TriangleAlert } from "lucide-react";
import { useTranslation } from "react-i18next";
import { loadFailure } from "../../errors.ts";
import { LoadFailed } from "../../load-failed.tsx";
import { useCan } from "../../permissions.ts";
import {
  AREAS,
  actionName,
  areaDescription,
  areaName,
  areasOf,
  heldAreas,
  missingBeside,
  offeredRights,
  rightName,
} from "../../rights.ts";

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

interface PermissionPickerProps extends Partial<FieldControl> {
  value: readonly string[];
  onChange: (value: string[]) => void;
  disabled?: boolean;
  /** For people, whom the dashboard offers no way to use some of them alone; a machine client calls the API itself. */
  forPeople?: boolean;
}

/**
 * Picks API permissions area by area. Any other action in an area also lets it be viewed, and taking the view away
 * takes the rest of that area with it.
 */
export function PermissionPicker({
  value,
  onChange,
  disabled = false,
  forPeople = false,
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

  // Alphabetical, as the API sends them: another order would count as a change.
  const change = (next: Iterable<string>) => onChange([...next].sort());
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
    change(next);
  };

  return (
    <Loading when={canRead && known.data === undefined}>
      <fieldset
        {...control}
        // Only a refused form moves here, to show what is missing.
        tabIndex={-1}
        aria-label={t("fields.permissions")}
        className="m-0 flex min-w-0 flex-col border-0 p-0"
      >
        {(canRead
          ? areasOf(offeredRights(catalog, held))
          : heldAreas(catalog)
        ).map(([area, actions]) => (
          <fieldset
            key={area}
            // Its boxes read "View" and "Change" as every other area's do.
            aria-label={areaName(area, t)}
            className="grid grid-cols-[minmax(0,1fr)_--spacing(21)_--spacing(37)] items-start gap-x-4 border-border-subtle border-t py-2.5 first:border-t-0 first:pt-0"
          >
            <div className="min-w-0">
              <div className="font-label">{areaName(area, t)}</div>
              <div className="text-meta text-text-3">
                {areaDescription(area, t)}
              </div>
              {forPeople ? (
                <MissingRight
                  area={area}
                  held={held}
                  onAdd={
                    disabled ? undefined : (right) => change([...held, right])
                  }
                />
              ) : null}
            </div>
            <div className="col-span-2 grid grid-cols-subgrid gap-y-1.5">
              {actions.map((action) => (
                <Checkbox
                  key={action}
                  className={cn("pt-0.5", COLUMN[action])}
                  label={actionName(action, t)}
                  checked={held.has(`${area}:${action}`)}
                  disabled={disabled}
                  onCheckedChange={(on) => toggle(area, action, on === true)}
                />
              ))}
            </div>
          </fieldset>
        ))}
      </fieldset>
    </Loading>
  );
}

/** Says that an area is of no use without a permission of another one, which one press adds. */
function MissingRight({
  area,
  held,
  onAdd,
}: {
  area: string;
  held: ReadonlySet<string>;
  onAdd: ((permission: string) => void) | undefined;
}) {
  const { t } = useTranslation("web");
  const missing = missingBeside(area, held);
  if (missing === undefined) return null;
  return (
    <div className="mt-1 flex flex-wrap items-center gap-x-2 text-small">
      <span className="flex items-center gap-1.5 text-warning">
        <TriangleAlert aria-hidden="true" size={14} className="shrink-0" />
        {t(missing.partly ? "access.needsPartly" : "access.needs", {
          rights: missing.oneOf.map((right) => rightName(right, t)),
        })}
      </span>
      {onAdd === undefined
        ? null
        : missing.oneOf.map((right) => (
            <Button
              key={right}
              kind="ghost"
              size="sm"
              icon={Plus}
              onClick={({ currentTarget }) => {
                // The button goes with what was missing, so the focus goes to the right that needed it.
                currentTarget
                  .closest("fieldset")
                  ?.querySelector<HTMLElement>("[aria-checked=true]")
                  ?.focus();
                onAdd(right);
              }}
            >
              {t("access.add", { right: rightName(right, t) })}
            </Button>
          ))}
    </div>
  );
}

/** A role's or a client's permissions on its page. */
export function PermissionsCard(props: PermissionPickerProps) {
  const { t } = useTranslation("web");
  return (
    <Card title={t("fields.permissions")}>
      <PermissionPicker {...props} />
    </Card>
  );
}

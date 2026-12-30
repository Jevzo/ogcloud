import { Ellipsis, type LucideIcon } from "lucide-react";
import { DropdownMenu } from "radix-ui";
import type { ReactElement, ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { cn } from "../lib/cn.ts";
import { type Press, usePending } from "../lib/pending.ts";
import { Button } from "./button.tsx";
import { optionRow, popoverSurface } from "./popover.tsx";

interface Action {
  label: string;
  /** One that answers a promise keeps the control it was chosen from busy until it settles. */
  onSelect: Press;
  danger?: boolean;
  disabled?: boolean;
}

export type MenuItem = Action &
  (
    | {
        icon: LucideIcon;
        /** One of a record's few most frequent actions (D-0210): an icon in its row, a button in its drawer. */
        inline?: boolean;
      }
    | { icon?: LucideIcon; inline?: false }
  );

export type MenuGroup = readonly MenuItem[];

type InlineItem = MenuItem & { icon: LucideIcon };

/** The entries that stand outside the menu as well, in the menu's order. */
export function inlineItems(groups: readonly MenuGroup[]): InlineItem[] {
  return groups
    .flat()
    .filter((item): item is InlineItem => item.inline === true);
}

interface MenuProps {
  trigger: ReactElement;
  /** Groups are separated by a line; destructive items belong in the last one. */
  groups: readonly MenuGroup[];
  align?: "start" | "end";
  side?: "top" | "right" | "bottom" | "left";
  /** Shown above the groups, e.g. who is signed in. */
  header?: ReactNode;
  /** Runs a chosen entry in place of the menu, whose trigger then shows that it runs. */
  run?: (press: Press) => void;
}

function groupKey(group: MenuGroup): string {
  return group.map((item) => item.label).join("|");
}

/** Groups without entries are left out, and a menu that would hold nothing is not drawn, its trigger included. */
export function Menu({
  trigger,
  groups,
  align = "end",
  side = "bottom",
  header,
  run = (press) => void press(),
}: MenuProps) {
  const filled = groups.filter((group) => group.length > 0);
  if (filled.length === 0) return null;
  return (
    <DropdownMenu.Root>
      <DropdownMenu.Trigger asChild>{trigger}</DropdownMenu.Trigger>
      <DropdownMenu.Portal>
        <DropdownMenu.Content
          align={align}
          side={side}
          sideOffset={6}
          collisionPadding={8}
          // The trigger gets the focus back, unless what was chosen took it on, as the page does that it opened.
          onCloseAutoFocus={(event) => {
            if (document.activeElement !== document.body)
              event.preventDefault();
          }}
          className={cn(popoverSurface, "min-w-52 p-1")}
        >
          {header === undefined ? null : (
            <div className="px-2 pt-1.5 pb-2">{header}</div>
          )}
          {filled.map((group, index) => (
            <DropdownMenu.Group key={groupKey(group)}>
              {index > 0 || header !== undefined ? (
                <DropdownMenu.Separator className="my-1 h-px bg-border-subtle" />
              ) : null}
              {group.map(
                ({
                  label,
                  icon: Icon,
                  onSelect,
                  danger = false,
                  disabled = false,
                }) => (
                  <DropdownMenu.Item
                    key={label}
                    disabled={disabled}
                    onSelect={() => run(onSelect)}
                    className={cn(
                      optionRow,
                      "data-disabled:cursor-not-allowed data-disabled:opacity-45",
                      danger && "text-danger data-highlighted:bg-danger-soft",
                    )}
                  >
                    {Icon ? (
                      <Icon aria-hidden="true" size={15} strokeWidth={1.75} />
                    ) : null}
                    {label}
                  </DropdownMenu.Item>
                ),
              )}
            </DropdownMenu.Group>
          ))}
        </DropdownMenu.Content>
      </DropdownMenu.Portal>
    </DropdownMenu.Root>
  );
}

/** Everything else that can be done, behind ⋯; nothing is drawn when there is nothing. */
export function MoreMenu({
  groups,
  inRow = false,
}: {
  groups: readonly MenuGroup[];
  /** Small and without a frame, at the end of a table's row; a page's header has it as a button among its others. */
  inRow?: boolean;
}) {
  const { t } = useTranslation("ui");
  const { busy, run } = usePending();
  return (
    <Menu
      groups={groups}
      run={run}
      trigger={
        <Button
          kind={inRow ? "ghost" : "secondary"}
          size={inRow ? "sm" : "md"}
          icon={Ellipsis}
          iconOnly
          loading={busy}
        >
          {t("actions.more")}
        </Button>
      }
    />
  );
}

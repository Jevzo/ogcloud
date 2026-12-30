import { Popover as Primitive } from "radix-ui";
import type { ComponentProps, ReactElement, ReactNode } from "react";
import { cn } from "../lib/cn.ts";

/** The floating surface menus, pickers and lists share. */
export const popoverSurface =
  "z-50 max-h-(--radix-popper-available-height) overflow-y-auto glass rounded-popover border border-border text-text shadow-popover outline-none data-[state=closed]:animate-pop-out data-[state=open]:animate-pop-in";

/** One entry of a menu or a list: Radix marks the one the keys or the pointer are on as highlighted, cmdk as selected. */
export const optionRow =
  "flex h-row cursor-pointer select-none items-center gap-2.5 rounded-[calc(var(--radius-popover)-8px)] px-2 outline-none data-highlighted:bg-surface-3 data-[selected=true]:bg-surface-3";

/** What dims the page behind a dialog, a drawer or ⌘K. */
export const overlayLook =
  "fixed inset-0 z-40 bg-scrim data-[state=closed]:animate-fade-out data-[state=open]:animate-fade-in";

interface PopoverProps
  extends Omit<ComponentProps<typeof Primitive.Root>, "children"> {
  trigger: ReactElement;
  children: ReactNode;
  align?: "start" | "center" | "end";
  className?: string;
  label?: string;
  /** Before it closes because of a press or a focus elsewhere, which Escape is not. */
  onLeave?: () => void;
}

export function Popover({
  trigger,
  children,
  align = "start",
  className,
  label,
  onLeave,
  ...root
}: PopoverProps) {
  return (
    <Primitive.Root {...root}>
      <Primitive.Trigger asChild>{trigger}</Primitive.Trigger>
      <Primitive.Portal>
        <Primitive.Content
          align={align}
          sideOffset={6}
          collisionPadding={8}
          aria-label={label}
          // Not Radix's "pressed outside", which comes only after the click that left.
          onBlur={(event) => {
            if (!event.currentTarget.contains(event.relatedTarget)) onLeave?.();
          }}
          className={cn(
            popoverSurface,
            "origin-(--radix-popover-content-transform-origin)",
            className,
          )}
        >
          {children}
        </Primitive.Content>
      </Primitive.Portal>
    </Primitive.Root>
  );
}

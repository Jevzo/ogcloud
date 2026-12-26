import { ConfirmDialog, type MenuItem, useToast } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { type NavigateOptions, useNavigate } from "@tanstack/react-router";
import { Trash2 } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useConfirmFailure } from "./errors.ts";
import { invalidatePaths } from "./queries.ts";

type Page = NonNullable<NavigateOptions["to"]>;

interface DeleteActionOptions {
  label: string;
  title: string;
  description: string;
  /** What must be typed first, since deleting cannot be undone (D-0210). */
  typedName: string;
  /** The toast once it is gone. */
  done: string;
  remove: () => Promise<unknown>;
  /** The list it was in: where the page goes, and what is read again. */
  list: Page;
  listPath: string;
}

/** Goes from a deleted record's page to its list; edits of what is gone are not asked about. */
export function useLeaveDeleted(list: Page): () => void {
  const navigate = useNavigate();
  return () => void navigate({ to: list, ignoreBlocker: true });
}

/** A detail page's delete, behind its ⋯ menu: a typed confirmation, a toast, then the way back to the list. */
export function useDeleteAction({
  label,
  title,
  description,
  typedName,
  done,
  remove,
  list,
  listPath,
}: DeleteActionOptions): { item: MenuItem; dialog: ReactNode } {
  const toast = useToast();
  const keepOpen = useConfirmFailure();
  const client = useQueryClient();
  const leave = useLeaveDeleted(list);
  const [open, setOpen] = useState(false);
  return {
    item: { label, icon: Trash2, danger: true, onSelect: () => setOpen(true) },
    dialog: (
      <ConfirmDialog
        open={open}
        onOpenChange={setOpen}
        title={title}
        description={description}
        confirmLabel={label}
        typedName={typedName}
        onConfirm={() =>
          remove()
            .then(() => {
              toast({ message: done });
              leave();
            }, keepOpen)
            // Last, so the page is left before the list says that its subject is gone.
            .finally(() => void invalidatePaths(client, [listPath]))
        }
      />
    ),
  };
}

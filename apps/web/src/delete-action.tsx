import { ConfirmDialog, type MenuItem, useToast } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { type NavigateOptions, useNavigate } from "@tanstack/react-router";
import { Trash2 } from "lucide-react";
import type { ReactNode } from "react";
import { useConfirmFailure } from "./errors.ts";
import { usePendingAction } from "./pending-action.ts";
import { invalidatePaths } from "./queries.ts";

type Page = NonNullable<NavigateOptions["to"]>;

/** Goes from a deleted record's page to its list; edits of what is gone are not asked about. */
export function useLeaveDeleted(
  list: Page,
  search: NavigateOptions["search"] = {},
): () => void {
  const navigate = useNavigate();
  return () => void navigate({ to: list, search, ignoreBlocker: true });
}

interface DeleteRecordOptions<T> {
  label: string;
  title: string;
  description: string;
  /** What must be typed first, since deleting cannot be undone (D-0210). */
  typedName: (record: T) => string;
  /** The toast once it is gone. */
  done: string;
  remove: (record: T) => Promise<unknown>;
  /** The list it was in, which is read again. */
  listPath: string;
  /** What else tells of it, read again too. */
  mentionedUnder?: string;
  onDeleted?: (() => void) | undefined;
}

/** Deletes one of a list's records, from its row or from its own page: a typed confirmation, then a toast. */
export function useDeleteRecord<T>({
  label,
  title,
  description,
  typedName,
  done,
  remove,
  listPath,
  mentionedUnder = listPath,
  onDeleted,
}: DeleteRecordOptions<T>): {
  itemFor: (record: T) => MenuItem;
  dialog: ReactNode;
} {
  const toast = useToast();
  const keepOpen = useConfirmFailure();
  const client = useQueryClient();
  const pending = usePendingAction<"delete", T>();
  const { target } = pending;
  return {
    itemFor: (record) => ({
      label,
      icon: Trash2,
      danger: true,
      onSelect: () => pending.open("delete", record),
    }),
    dialog:
      target === undefined ? null : (
        <ConfirmDialog
          open={pending.isOpen("delete")}
          onOpenChange={pending.onOpenChange}
          title={title}
          description={description}
          confirmLabel={label}
          typedName={typedName(target)}
          onConfirm={() =>
            remove(target)
              .then(() => {
                toast({ message: done });
                onDeleted?.();
              }, keepOpen)
              // Last and not waited for, so its page is left before a read says that it is gone.
              .finally(
                () => void invalidatePaths(client, [listPath, mentionedUnder]),
              )
          }
        />
      ),
  };
}

interface DeleteActionOptions
  extends Omit<
    DeleteRecordOptions<null>,
    "typedName" | "remove" | "onDeleted"
  > {
  typedName: string;
  remove: () => Promise<unknown>;
  /** Where the page goes once its subject is gone. */
  list: Page;
}

/** A detail page's delete, behind its ⋯ menu: as a record's, then the way back to the list. */
export function useDeleteAction({
  typedName,
  remove,
  list,
  ...texts
}: DeleteActionOptions): { item: MenuItem; dialog: ReactNode } {
  const { itemFor, dialog } = useDeleteRecord<null>({
    ...texts,
    typedName: () => typedName,
    remove,
    onDeleted: useLeaveDeleted(list),
  });
  return { item: itemFor(null), dialog };
}

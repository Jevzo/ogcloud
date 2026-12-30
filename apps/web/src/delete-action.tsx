import { ConfirmDialog, type MenuItem } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { type NavigateOptions, useNavigate } from "@tanstack/react-router";
import { Trash2 } from "lucide-react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "./errors.ts";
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
  /** The menu's entry and the dialog's button, such as "Delete role". */
  label: string;
  /** What the record goes by: the question asks for it, it must be typed (D-0210), and the toast says that it is gone. */
  name: (record: T) => string;
  /** What goes with it. */
  description: string | ((record: T) => ReactNode);
  remove: (record: T) => Promise<unknown>;
  /** The lists that show it, which are read again. */
  listPaths: readonly string[];
  /** On its own page: leaves it. */
  onDeleted?: ((record: T) => void) | undefined;
}

export interface Deletion<T> {
  itemFor: (record: T) => MenuItem;
  dialog: ReactNode;
}

/** Deletes a record for good, from its row or from its own page: a typed confirmation, then a toast. */
export function useDeleteRecord<T>({
  label,
  name,
  description,
  remove,
  listPaths,
  onDeleted,
}: DeleteRecordOptions<T>): Deletion<T> {
  const { t } = useTranslation("web");
  const client = useQueryClient();
  const pending = usePendingAction<"delete", T>();
  const send = useSend(remove, {
    record: name,
    done: (_, record) => t("delete.done", { name: name(record) }),
    onDone: (_, record) => onDeleted?.(record),
  });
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
          title={t("delete.title", { name: name(target) })}
          description={
            typeof description === "string" ? description : description(target)
          }
          confirmLabel={label}
          typedName={name(target)}
          onConfirm={() =>
            // Last and not waited for, so its page is left before a read says that it is gone.
            send(target).finally(() => void invalidatePaths(client, listPaths))
          }
        />
      ),
  };
}

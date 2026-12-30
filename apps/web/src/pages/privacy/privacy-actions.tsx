import {
  getLogAuditQueryKey,
  usePrivacyErasePlayer,
  usePrivacyEraseUser,
  usePrivacyExportPlayerHook,
  usePrivacyExportUserHook,
} from "@ogcloud/api-client/react";
import { ConfirmDialog, type MenuItem } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { Download, Eraser } from "lucide-react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { saveJson } from "../../files.ts";
import { usePendingAction } from "../../pending-action.ts";
import { useCan, useIsOwner, useMe } from "../../permissions.ts";
import { invalidatePaths } from "../../queries.ts";
import { useSignOut } from "../../session-context.ts";

/** Someone whose stored data can be exported or erased (D-0049): a player by uuid, a dashboard user by id. */
export interface PrivacySubject {
  kind: "player" | "user";
  id: string;
  name: string;
  /** An owner's account, which only owners may erase (D-0094). */
  owner?: boolean;
  /** Whether a player is on the network, whom the API erases only once they have left (D-0107). */
  online?: boolean;
}

/**
 * Exports as a JSON download and erasure behind the subject's typed name, since it cannot be undone (D-0107, D-0210).
 * [onErased] runs after an erasure, e.g. to leave the subject's page; readers who erased themselves leave the dashboard.
 */
export function usePrivacyActions(
  onErased: (subject: PrivacySubject) => void = () => undefined,
): {
  itemsFor: (subject: PrivacySubject) => MenuItem[];
  exportData: (subject: PrivacySubject) => Promise<boolean>;
  askErase: (subject: PrivacySubject) => void;
  canExport: boolean;
  canErase: boolean;
  mayErase: (subject: PrivacySubject) => boolean;
  dialogs: ReactNode;
} {
  const { t } = useTranslation("web");
  const queries = useQueryClient();
  const canExport = useCan("privacy:export");
  const canErase = useCan("privacy:erase");
  const callerIsOwner = useIsOwner();
  const mayErase = (target: PrivacySubject) =>
    canErase &&
    target.online !== true &&
    (target.owner !== true || callerIsOwner);
  const exportPlayer = usePrivacyExportPlayerHook();
  const exportUser = usePrivacyExportUserHook();
  const erasePlayer = usePrivacyErasePlayer();
  const eraseUser = usePrivacyEraseUser();
  const pending = usePendingAction<"erase", PrivacySubject>();
  const { id: ownId } = useMe();
  const leaveDashboard = useSignOut();
  const isOwn = ({ kind, id }: PrivacySubject) =>
    kind === "user" && id === ownId;

  const exportData = useSend(
    ({ kind, id }: PrivacySubject): Promise<{ data: object }> =>
      kind === "player" ? exportPlayer(id) : exportUser(id),
    {
      record: ({ name }) => name,
      done: (_, { name }) => t("privacy.exported", { name }),
      onDone: ({ data }, { kind, name }) => {
        saveJson(data, `ogcloud-${kind}-${name}.json`);
        // The audit log holds the export now.
        void invalidatePaths(queries, [getLogAuditQueryKey()[0]]);
      },
    },
  );
  const erase = useSend(
    ({ kind, id }: PrivacySubject) =>
      kind === "player"
        ? erasePlayer.mutateAsync({ uuid: id })
        : eraseUser.mutateAsync({ id }),
    {
      record: ({ name }) => name,
      done: (_, { name }) => t("privacy.erased", { name }),
      onDone: (_, subject) => {
        if (isOwn(subject)) {
          void leaveDashboard();
          return;
        }
        void queries.invalidateQueries();
        onErased(subject);
      },
    },
  );

  const subject = pending.target;
  return {
    itemsFor: (target) => [
      ...(canExport
        ? [
            {
              label: t("privacy.export"),
              icon: Download,
              onSelect: () => exportData(target),
            },
          ]
        : []),
      ...(mayErase(target)
        ? [
            {
              label: t("privacy.erase"),
              icon: Eraser,
              danger: true,
              onSelect: () => pending.open("erase", target),
            },
          ]
        : []),
    ],
    exportData,
    askErase: (target) => pending.open("erase", target),
    canExport,
    canErase,
    mayErase,
    dialogs: (
      <ConfirmDialog
        open={pending.isOpen("erase")}
        onOpenChange={pending.onOpenChange}
        title={t("privacy.eraseTitle", { name: subject?.name ?? "" })}
        description={
          subject?.kind !== "user"
            ? t("privacy.erasePlayerDescription")
            : isOwn(subject)
              ? t("privacy.eraseOwnDescription")
              : t("privacy.eraseUserDescription")
        }
        confirmLabel={t("privacy.erase")}
        typedName={subject?.name ?? ""}
        onConfirm={() => (subject === undefined ? undefined : erase(subject))}
      />
    ),
  };
}

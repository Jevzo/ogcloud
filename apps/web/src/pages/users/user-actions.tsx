import type { UserView } from "@ogcloud/api-client";
import {
  getUserListQueryKey,
  useUserDelete,
  useUserResetPassword,
  useUserRevokeLogins,
  useUserUnlinkMinecraft,
} from "@ogcloud/api-client/react";
import {
  ActionDialog,
  ConfirmDialog,
  type MenuItem,
  type Press,
  useOnOpen,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { KeyRound, LogOut, type LucideIcon, Unlink } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import { type Deletion, useDeleteRecord } from "../../delete-action.tsx";
import { useSend } from "../../errors.ts";
import { usePendingAction } from "../../pending-action.ts";
import { isOwner, useCan, useIsOwner, useMe } from "../../permissions.ts";
import { invalidatePaths } from "../../queries.ts";
import { NewPasswordField, passwordProblem } from "./new-password-field.tsx";
import { useRoleNames } from "./role-names.ts";

export type UserAction = "reset" | "signOut" | "unlink";

/**
 * A dashboard user's account actions with their confirmations. Holders of `users:write` manage everyone but owners,
 * whom only owners manage (D-0094); each of these ends the user's logins except unlinking.
 */
export function useUserActions(onDeleted?: () => void): {
  canManage: (user: UserView) => boolean;
  open: (action: UserAction, user: UserView) => void;
  /** The actions the caller may take on this user, by name; none for a user they may not manage. */
  itemsFor: (user: UserView) => Partial<Record<UserAction, MenuItem>>;
  remove: Deletion<UserView>;
  dialogs: ReactNode;
} {
  const { t } = useTranslation("web");
  const queries = useQueryClient();
  const canWrite = useCan("users:write");
  const callerIsOwner = useIsOwner();
  const { id: ownId, permissions: granted } = useMe();
  const roles = useRoleNames();
  const pending = usePendingAction<UserAction, UserView>();
  const usersPath = getUserListQueryKey()[0];
  const reset = useUserResetPassword();
  const signOut = useUserRevokeLogins();
  const unlink = useUserUnlinkMinecraft({
    mutation: { onSettled: () => invalidatePaths(queries, [usersPath]) },
  });
  const deleteUser = useUserDelete();
  const remove = useDeleteRecord<UserView>({
    label: t("users.actions.delete"),
    name: ({ username }) => username,
    description: t("users.actions.deleteDescription"),
    remove: ({ id }) => deleteUser.mutateAsync({ id }),
    listPaths: [usersPath],
    onDeleted,
  });

  const canManage = (user: UserView) =>
    canWrite && (callerIsOwner || !isOwner(user));
  // Refused for oneself, whose account page asks for the current password (D-0329), and for someone with more rights
  // (D-0304); without `roles:read` only the API can tell.
  const canReset = (user: UserView) =>
    canManage(user) &&
    user.id !== ownId &&
    roles
      .permissionsOf(user.roleId)
      .every((permission) => granted.includes(permission));
  const user = pending.target;
  const name = user?.username ?? "";
  const sendReset = useSend(reset.mutateAsync, {
    done: t("users.actions.resetDone", { name }),
  });
  const sendSignOut = useSend(signOut.mutateAsync, {
    done: t("users.actions.signOutDone", { name }),
  });
  const sendUnlink = useSend(unlink.mutateAsync, {
    done: t("users.actions.unlinkDone", { name }),
  });

  return {
    canManage,
    open: pending.open,
    remove,
    itemsFor: (target) => {
      if (!canManage(target)) return {};
      const item = (action: UserAction, icon: LucideIcon) => ({
        label: t(`users.actions.${action}`),
        icon,
        onSelect: () => pending.open(action, target),
      });
      return {
        ...(canReset(target) ? { reset: item("reset", KeyRound) } : {}),
        signOut: item("signOut", LogOut),
        ...(target.linkedPlayerUuid == null
          ? {}
          : { unlink: item("unlink", Unlink) }),
      };
    },
    dialogs: (
      <>
        <ResetPasswordDialog
          open={pending.isOpen("reset")}
          onOpenChange={pending.onOpenChange}
          name={name}
          onSubmit={(password) =>
            user === undefined
              ? undefined
              : sendReset({ id: user.id, data: { password } })
          }
        />
        <ConfirmDialog
          open={pending.isOpen("signOut")}
          onOpenChange={pending.onOpenChange}
          title={t("users.actions.signOutTitle", { name })}
          description={t("users.actions.signOutDescription")}
          confirmLabel={t("users.actions.signOut")}
          danger
          onConfirm={() =>
            user === undefined ? undefined : sendSignOut({ id: user.id })
          }
        />
        <ConfirmDialog
          open={pending.isOpen("unlink")}
          onOpenChange={pending.onOpenChange}
          title={t("users.actions.unlinkTitle", { name })}
          description={t("users.actions.unlinkDescription", {
            player: user?.linkedPlayerName ?? "",
          })}
          confirmLabel={t("users.actions.unlink")}
          danger
          onConfirm={() =>
            user === undefined ? undefined : sendUnlink({ id: user.id })
          }
        />
      </>
    ),
  };
}

function ResetPasswordDialog({
  open,
  onOpenChange,
  name,
  onSubmit,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  name: string;
  onSubmit: (password: string) => ReturnType<Press>;
}) {
  const { t } = useTranslation("web");
  const [password, setPassword] = useState("");
  useOnOpen(open, () => setPassword(""));
  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("users.actions.resetTitle", { name })}
      description={t("users.actions.resetDescription")}
      submitLabel={t("users.actions.reset")}
      onSubmit={() => onSubmit(password)}
      problems={{ password: passwordProblem(password, t) }}
    >
      <NewPasswordField value={password} onChange={setPassword} />
    </ActionDialog>
  );
}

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
  type MenuGroup,
  type Press,
  useOnOpen,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { KeyRound, LogOut, Unlink } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import { type Deletion, useDeleteRecord } from "../../delete-action.tsx";
import { useSend } from "../../errors.ts";
import { NewPasswordField, passwordProblem } from "../../passwords.tsx";
import { usePendingAction } from "../../pending-action.ts";
import { isOwner, useCan, useIsOwner, useMe } from "../../permissions.ts";
import { invalidatePaths } from "../../queries.ts";
import { useSignOut } from "../../session-context.ts";
import {
  type PrivacySubject,
  usePrivacyActions,
} from "../privacy/privacy-actions.tsx";
import { useRoles } from "./roles.ts";

type UserAction = "reset" | "signOut" | "unlink";

const subjectOf = (user: UserView): PrivacySubject => ({
  kind: "user",
  id: user.id,
  name: user.username,
  owner: isOwner(user),
});

/**
 * What can be done with a dashboard user's account, with the confirmations. Holders of `users:write` manage everyone
 * but owners, whom only owners manage (D-0094). `onGone` leaves the page of a user who was deleted or erased; readers
 * who did that to themselves, or signed themselves out, leave the dashboard.
 */
export function useUserActions(onGone: () => void = () => undefined): {
  canManage: (user: UserView) => boolean;
  /** A new password is the everyday one, so it is `inline`. */
  actionsFor: (user: UserView) => MenuGroup[];
  remove: Deletion<UserView>;
  dialogs: ReactNode;
} {
  const { t } = useTranslation("web");
  const queries = useQueryClient();
  const canWrite = useCan("users:write");
  const callerIsOwner = useIsOwner();
  const { id: ownId, permissions: granted } = useMe();
  const { permissionsOf } = useRoles();
  const pending = usePendingAction<UserAction, UserView>();
  const leaveDashboard = useSignOut();
  const isOwn = ({ id }: { id: string }) => id === ownId;
  const gone = (user: { id: string }) =>
    isOwn(user) ? void leaveDashboard() : onGone();
  const privacy = usePrivacyActions(gone);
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
    description: (user) =>
      t(
        isOwn(user)
          ? "users.actions.deleteOwnDescription"
          : privacy.mayErase(subjectOf(user))
            ? "users.actions.deleteOrEraseDescription"
            : "users.actions.deleteDescription",
      ),
    remove: ({ id }) => deleteUser.mutateAsync({ id }),
    listPaths: [usersPath],
    onDeleted: gone,
  });

  const canManage = (user: UserView) =>
    canWrite && (callerIsOwner || !isOwner(user));
  // Refused for someone with more rights (D-0304); without `roles:read` only the API can tell.
  const canReset = (user: UserView) =>
    permissionsOf(user.roleId).every((permission) =>
      granted.includes(permission),
    );
  // One's own password and Minecraft account are changed on the account page (D-0329).
  const accountActions = (user: UserView): MenuGroup[] => {
    const ask = (action: UserAction) => ({
      label: t(`users.actions.${action}`),
      onSelect: () => pending.open(action, user),
    });
    return [
      [
        ...(!isOwn(user) && canReset(user)
          ? [{ ...ask("reset"), icon: KeyRound, inline: true }]
          : []),
        // Whoever may not sign in is signed in nowhere.
        ...(user.enabled ? [{ ...ask("signOut"), icon: LogOut }] : []),
      ],
      isOwn(user) || user.linkedPlayerUuid == null
        ? []
        : [{ ...ask("unlink"), icon: Unlink }],
    ];
  };

  const user = pending.target;
  const own = user !== undefined && isOwn(user);
  const name = user?.username ?? "";
  const sendReset = useSend(reset.mutateAsync, {
    record: () => name,
    done: t("users.actions.resetDone", { name }),
  });
  const sendSignOut = useSend(signOut.mutateAsync, {
    record: () => name,
    done: t("users.actions.signOutDone", { name }),
    onDone: (_, signedOut) =>
      isOwn(signedOut) ? void leaveDashboard() : undefined,
  });
  const sendUnlink = useSend(unlink.mutateAsync, {
    record: () => name,
    done: t("users.actions.unlinkDone", { name }),
  });

  return {
    canManage,
    actionsFor: (target) => [
      ...(canManage(target) ? accountActions(target) : []),
      privacy.itemsFor(subjectOf(target)),
    ],
    remove,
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
          title={
            own
              ? t("users.actions.signOutOwnTitle")
              : t("users.actions.signOutTitle", { name })
          }
          description={t(
            own
              ? "users.actions.signOutOwnDescription"
              : "users.actions.signOutDescription",
          )}
          confirmLabel={t("users.actions.signOut")}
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
          onConfirm={() =>
            user === undefined ? undefined : sendUnlink({ id: user.id })
          }
        />
        {privacy.dialogs}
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

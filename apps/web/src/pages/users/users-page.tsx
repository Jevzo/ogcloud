import type { UserView } from "@ogcloud/api-client";
import {
  getUserListQueryKey,
  useUserCreate,
  useUserListHook,
} from "@ogcloud/api-client/react";
import {
  ActionDialog,
  Badge,
  Button,
  CheckedField,
  cn,
  columnsFor,
  Input,
  PageHeader,
  Select,
  useOnOpen,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate } from "@tanstack/react-router";
import { Plus, UserRound, Users } from "lucide-react";
import { useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { agoColumn } from "../../columns.tsx";
import { DetailRow, Mono } from "../../details.tsx";
import { useSend } from "../../errors.ts";
import { RECORD_LINK } from "../../links.tsx";
import { ListPage } from "../../list-page.tsx";
import { usePaged } from "../../paged.ts";
import { useIsOwner, useMe } from "../../permissions.ts";
import { placeholderUser } from "../../placeholders.ts";
import { invalidatePaths } from "../../queries.ts";
import { RecordList } from "../../record-list.tsx";
import { NewPasswordField, passwordProblem } from "./new-password-field.tsx";
import { useRoleNames } from "./role-names.ts";
import { SignInRulesCard } from "./sign-in-rules-card.tsx";
import { useUserActions } from "./user-actions.tsx";
import { UserStatusBadge } from "./user-status.tsx";

const columns = columnsFor<UserView>();

/** Everyone who signs in to the dashboard, with their role and Minecraft link. */
export function UsersPage() {
  const { t } = useTranslation("web");
  const me = useMe();
  const isOwner = useIsOwner();
  const roles = useRoleNames();
  const actions = useUserActions();
  const fetchUsers = useUserListHook();
  const users = usePaged(getUserListQueryKey(), fetchUsers);
  const [creating, setCreating] = useState(false);

  const userColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("username", {
          header: () => t("users.columns.user"),
          meta: { text: "short" },
          cell: (cell) => (
            <span className="flex items-center gap-2">
              <Link
                to="/users/$userId"
                params={{ userId: cell.row.original.id }}
                className={cn(RECORD_LINK, "min-w-0 truncate")}
              >
                {cell.getValue()}
              </Link>
              {cell.row.original.id === me.id ? (
                <Badge tone="highlight" icon={UserRound}>
                  {t("users.you")}
                </Badge>
              ) : null}
            </span>
          ),
        }),
        columns.accessor("enabled", {
          header: () => t("users.columns.status"),
          cell: (cell) => <UserStatusBadge enabled={cell.getValue()} />,
        }),
        columns.accessor("email", {
          header: () => t("users.columns.email"),
          meta: { text: "short" },
          cell: (cell) => (
            <span className="text-text-2">{cell.getValue()}</span>
          ),
        }),
        columns.accessor((user) => roles.nameOf(user.roleId), {
          id: "role",
          header: () => t("users.columns.role"),
          meta: { text: "short" },
        }),
        columns.accessor((user) => user.linkedPlayerName ?? "", {
          id: "minecraft",
          header: () => t("users.columns.minecraft"),
          cell: (cell) =>
            cell.getValue() === "" ? (
              <span className="text-text-3">{t("users.notLinked")}</span>
            ) : (
              <span className="font-mono text-mono">{cell.getValue()}</span>
            ),
        }),
        agoColumn(
          columns,
          "lastLoginAt",
          t("users.columns.lastLogin"),
          (user) => user.lastLoginAt,
        ),
        agoColumn(
          columns,
          "createdAt",
          t("users.columns.created"),
          (user) => user.createdAt,
        ),
      ]),
    [t, me.id, roles],
  );

  const createButton = isOwner ? (
    <Button kind="primary" icon={Plus} onClick={() => setCreating(true)}>
      {t("users.create.title")}
    </Button>
  ) : undefined;

  return (
    <ListPage>
      <PageHeader title={t("nav.users")} actions={createButton} />
      <SignInRulesCard />
      <RecordList
        label={t("nav.users")}
        list={users}
        columns={userColumns}
        getRowId={({ id }) => id}
        placeholder={placeholderUser}
        empty={{
          icon: Users,
          title: t("users.empty"),
          description: t("users.emptyDescription"),
          action: createButton,
        }}
        page={({ id }) => ({ to: "/users/$userId", params: { userId: id } })}
        actions={(user) => {
          const { reset, signOut, unlink } = actions.itemsFor(user);
          return [
            [reset, signOut, unlink].filter((item) => item !== undefined),
          ];
        }}
        remove={actions.remove}
        mayRemove={actions.canManage}
        drawer={(user) => ({
          title: user.username,
          badges: <UserStatusBadge enabled={user.enabled} />,
          facts: (
            <>
              <DetailRow label={t("users.columns.email")}>
                {user.email}
              </DetailRow>
              <DetailRow label={t("users.columns.role")}>
                {roles.nameOf(user.roleId)}
              </DetailRow>
              <DetailRow label={t("users.columns.minecraft")}>
                {user.linkedPlayerName == null ? (
                  <span className="text-text-3">{t("users.notLinked")}</span>
                ) : (
                  <Mono>{user.linkedPlayerName}</Mono>
                )}
              </DetailRow>
              <DetailRow label={t("users.columns.lastLogin")}>
                <Ago at={user.lastLoginAt} className="" />
              </DetailRow>
              <DetailRow label={t("users.columns.created")}>
                <Ago at={user.createdAt} className="" />
              </DetailRow>
            </>
          ),
        })}
      />
      <CreateUserDialog
        open={creating}
        onOpenChange={setCreating}
        roles={roles.options}
      />
      {actions.dialogs}
    </ListPage>
  );
}

/** Owners add users with a first password they pass on; the user changes it (D-0094). */
function CreateUserDialog({
  open,
  onOpenChange,
  roles,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  roles: { value: string; label: string }[];
}) {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const queries = useQueryClient();
  const [username, setUsername] = useState("");
  const [email, setEmail] = useState("");
  const [roleId, setRoleId] = useState<string | undefined>(undefined);
  const [password, setPassword] = useState("");
  useOnOpen(open, () => {
    setUsername("");
    setEmail("");
    setRoleId(undefined);
    setPassword("");
  });
  const create = useUserCreate({
    mutation: {
      onSettled: () => invalidatePaths(queries, [getUserListQueryKey()[0]]),
    },
  });
  const send = useSend(create.mutateAsync, {
    done: ({ data }) => t("users.create.done", { name: data.username }),
    onDone: ({ data }) =>
      void navigate({ to: "/users/$userId", params: { userId: data.id } }),
  });

  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("users.create.title")}
      description={t("users.create.description")}
      submitLabel={t("users.create.submit")}
      problems={{
        username: username.trim() === "" ? t("forms.required") : undefined,
        email: email.includes("@") ? undefined : t("forms.email"),
        role: roleId === undefined ? t("forms.choose") : undefined,
        password: passwordProblem(password, t),
      }}
      onSubmit={() =>
        roleId === undefined
          ? undefined
          : send({
              data: {
                username: username.trim(),
                email: email.trim(),
                roleId,
                password,
              },
            })
      }
    >
      <CheckedField name="username" label={t("users.form.username")}>
        {(control) => (
          <Input
            {...control}
            value={username}
            autoComplete="off"
            onChange={(event) => setUsername(event.target.value)}
          />
        )}
      </CheckedField>
      <CheckedField name="email" label={t("users.form.email")}>
        {(control) => (
          <Input
            {...control}
            type="email"
            value={email}
            autoComplete="off"
            onChange={(event) => setEmail(event.target.value)}
          />
        )}
      </CheckedField>
      <CheckedField name="role" label={t("users.form.role")}>
        {(control) => (
          <Select
            {...control}
            options={roles}
            value={roleId}
            placeholder={t("users.form.rolePlaceholder")}
            onValueChange={setRoleId}
          />
        )}
      </CheckedField>
      <NewPasswordField value={password} onChange={setPassword} />
    </ActionDialog>
  );
}

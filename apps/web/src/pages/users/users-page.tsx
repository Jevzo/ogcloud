import type { UserView } from "@ogcloud/api-client";
import { getUserListQueryKey, useUserCreate } from "@ogcloud/api-client/react";
import {
  ActionDialog,
  Button,
  CheckedField,
  columnsFor,
  FilterBar,
  Input,
  PageHeader,
  Segmented,
  Select,
  useOnOpen,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { Plus, Users } from "lucide-react";
import { useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { agoColumn } from "../../columns.tsx";
import { DetailRow } from "../../details.tsx";
import { useSend } from "../../errors.ts";
import { UserLink } from "../../links.tsx";
import { useListFilters } from "../../list-filters.ts";
import { ListPage, SearchFilter } from "../../list-page.tsx";
import { inFull } from "../../paged.ts";
import { NewPasswordField, passwordProblem } from "../../passwords.tsx";
import { useIsOwner } from "../../permissions.ts";
import { placeholderUser } from "../../placeholders.ts";
import { invalidatePaths } from "../../queries.ts";
import { RecordList } from "../../record-list.tsx";
import { accountProblems } from "./account-rules.ts";
import { useEveryUser } from "./every-user.ts";
import { rolesOf, useRoles } from "./roles.ts";
import { SignInRulesCard } from "./sign-in-rules-card.tsx";
import { useUserActions } from "./user-actions.tsx";
import {
  LinkedPlayer,
  UserBadges,
  UserStatusBadge,
  YouBadge,
} from "./user-look.tsx";

const columns = columnsFor<UserView>();
const STATES = ["all", "enabled", "disabled"] as const;
type State = (typeof STATES)[number];
// No role's id is "*".
const ALL_ROLES = "*";

export const USER_FILTERS = {
  rest: { state: "all" as State, role: ALL_ROLES, search: "" },
  takes: { state: (value: string) => STATES.some((state) => state === value) },
};
type UserFilters = typeof USER_FILTERS.rest;

/** Whether the user is in the state, holds the role and goes by the text: by name, email or Minecraft name. */
function matches(user: UserView, { state, role, search }: UserFilters) {
  const text = search.trim().toLowerCase();
  return (
    (state === "all" || user.enabled === (state === "enabled")) &&
    (role === ALL_ROLES || user.roleId === role) &&
    [user.username, user.email, user.linkedPlayerName ?? ""].some((name) =>
      name.toLowerCase().includes(text),
    )
  );
}

/** Everyone who signs in to the dashboard, with their role and Minecraft link, narrowed by name, state and role. */
export function UsersPage() {
  const { t } = useTranslation("web");
  const isOwner = useIsOwner();
  const actions = useUserActions();
  const everyone = useEveryUser(true);
  const { filters, active, set, clear } = useListFilters(USER_FILTERS);
  const [creating, setCreating] = useState(false);
  const users = everyone.data ?? [];

  const userColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("username", {
          header: () => t("users.columns.user"),
          meta: { text: "short" },
          cell: (cell) => (
            <span className="flex items-center gap-2">
              <UserLink own id={cell.row.original.id}>
                {cell.getValue()}
              </UserLink>
              <YouBadge user={cell.row.original} />
            </span>
          ),
        }),
        columns.accessor("enabled", {
          header: () => t("users.columns.state"),
          cell: (cell) => <UserStatusBadge enabled={cell.getValue()} />,
        }),
        columns.accessor("email", {
          header: () => t("users.columns.email"),
          meta: { text: "short" },
          cell: (cell) => (
            <span className="text-text-2">{cell.getValue()}</span>
          ),
        }),
        columns.accessor("roleName", {
          header: () => t("users.columns.role"),
          meta: { text: "short" },
        }),
        columns.accessor((user) => user.linkedPlayerName ?? "", {
          id: "minecraft",
          header: () => t("users.columns.minecraft"),
          cell: (cell) => <LinkedPlayer user={cell.row.original} />,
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
    [t],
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
      <FilterBar onClear={active ? clear : undefined}>
        <Segmented
          label={t("users.columns.state")}
          options={STATES.map((value) => ({
            value,
            label:
              value === "all"
                ? t("users.filters.allStates")
                : t(`users.status.${value}`),
          }))}
          value={filters.state}
          onValueChange={(next) => set("state", next)}
        />
        <Select
          className="w-40"
          aria-label={t("users.columns.role")}
          options={[
            { value: ALL_ROLES, label: t("users.filters.allRoles") },
            ...rolesOf(users),
          ]}
          value={filters.role}
          onValueChange={(next) => set("role", next)}
        />
        <SearchFilter
          label={t("users.filters.search")}
          value={filters.search}
          onChange={(next) => set("search", next)}
        />
      </FilterBar>
      <RecordList
        label={t("nav.users")}
        list={inFull(
          everyone,
          users.filter((user) => matches(user, filters)),
        )}
        columns={userColumns}
        getRowId={({ id }) => id}
        placeholder={placeholderUser}
        empty={{
          icon: Users,
          title: t("users.empty"),
          description: t("users.emptyDescription"),
          action: createButton,
          narrowed: active
            ? { title: t("users.filters.empty"), clear }
            : undefined,
        }}
        page={({ id }) => ({ to: "/users/$userId", params: { userId: id } })}
        actions={actions.actionsFor}
        remove={actions.remove}
        mayRemove={actions.canManage}
        drawer={(user) => ({
          title: user.username,
          badges: <UserBadges user={user} />,
          facts: (
            <>
              <DetailRow label={t("users.columns.email")}>
                {user.email}
              </DetailRow>
              <DetailRow label={t("users.columns.role")}>
                {user.roleName}
              </DetailRow>
              <DetailRow label={t("users.columns.minecraft")}>
                <LinkedPlayer user={user} />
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
      <CreateUserDialog open={creating} onOpenChange={setCreating} />
      {actions.dialogs}
    </ListPage>
  );
}

/** Owners add users with a first password they pass on; the user changes it (D-0094). */
function CreateUserDialog({
  open,
  onOpenChange,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const queries = useQueryClient();
  const { options: roles } = useRoles();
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
      submitLabel={t("users.create.title")}
      problems={{
        ...accountProblems({ username, email }, t),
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

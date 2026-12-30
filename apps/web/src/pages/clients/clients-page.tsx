import type {
  OAuthClientCredentials,
  OAuthClientView,
} from "@ogcloud/api-client";
import {
  getOauthClientListQueryKey,
  useOauthClientCreate,
  useOauthClientList,
} from "@ogcloud/api-client/react";
import {
  ActionDialog,
  Button,
  CheckedField,
  columnsFor,
  Input,
  PageHeader,
  useOnOpen,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate } from "@tanstack/react-router";
import { Bot, Plus } from "lucide-react";
import { useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { agoColumn, monoColumn } from "../../columns.tsx";
import { DetailRow, Mono, Unknown } from "../../details.tsx";
import { useSend } from "../../errors.ts";
import { useFormat } from "../../format.ts";
import { RECORD_LINK } from "../../links.tsx";
import { ListPage } from "../../list-page.tsx";
import { inFull } from "../../paged.ts";
import { useIsOwner } from "../../permissions.ts";
import { placeholderClient } from "../../placeholders.ts";
import { invalidatePaths } from "../../queries.ts";
import { RecordList } from "../../record-list.tsx";
import { HeldRights } from "../roles/held-rights.tsx";
import { PermissionPicker } from "../roles/permission-picker.tsx";
import { ClientBadge, useDeleteClient } from "./client-look.tsx";
import { SecretDialog, useRotateSecret } from "./secret-dialog.tsx";

const columns = columnsFor<OAuthClientView>();

/** Machine clients for scripts, bots and CI (D-0040), next to OgCloud's own apps. */
export function ClientsPage() {
  const { t } = useTranslation("web");
  const format = useFormat();
  const navigate = useNavigate();
  const isOwner = useIsOwner();
  const clients = useOauthClientList();
  const remove = useDeleteClient();
  const secret = useRotateSecret();
  const openClient = (clientId: string) =>
    void navigate({ to: "/clients/$clientId", params: { clientId } });
  const [creating, setCreating] = useState(false);
  const [created, setCreated] = useState<OAuthClientCredentials | null>(null);

  const clientColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("name", {
          header: () => t("clients.columns.name"),
          meta: { text: "short" },
          cell: (cell) => (
            <Link
              to="/clients/$clientId"
              params={{ clientId: cell.row.original.clientId }}
              className={RECORD_LINK}
            >
              {cell.getValue()}
            </Link>
          ),
        }),
        monoColumn(
          columns,
          "clientId",
          t("clients.columns.clientId"),
          (client) => client.clientId,
        ),
        columns.accessor("firstParty", {
          header: () => t("clients.columns.type"),
          cell: ({ row }) => <ClientBadge client={row.original} />,
        }),
        columns.accessor((client) => client.scopes.length, {
          id: "scopes",
          header: () => t("clients.columns.permissions"),
          meta: { numeric: true },
          cell: (cell) =>
            cell.row.original.firstParty ? (
              <Unknown />
            ) : (
              format.number(cell.getValue())
            ),
        }),
        agoColumn(
          columns,
          "createdAt",
          t("clients.columns.created"),
          (client) => client.createdAt,
        ),
      ]),
    [t, format],
  );

  const createButton = isOwner ? (
    <Button kind="primary" icon={Plus} onClick={() => setCreating(true)}>
      {t("clients.create.title")}
    </Button>
  ) : undefined;

  return (
    <ListPage>
      <PageHeader title={t("nav.clients")} actions={createButton} />
      <RecordList
        label={t("nav.clients")}
        list={inFull(clients)}
        columns={clientColumns}
        getRowId={({ clientId }) => clientId}
        placeholder={placeholderClient}
        empty={{
          icon: Bot,
          title: t("clients.empty"),
          description: t("clients.emptyDescription"),
          action: createButton,
        }}
        page={({ clientId }) => ({
          to: "/clients/$clientId",
          params: { clientId },
        })}
        actions={(client) =>
          isOwner && !client.firstParty ? [[secret.itemFor(client)]] : []
        }
        remove={isOwner ? remove : undefined}
        mayRemove={({ firstParty }) => !firstParty}
        drawer={(client) => ({
          title: client.name,
          badges: <ClientBadge client={client} />,
          facts: (
            <>
              <DetailRow label={t("clients.columns.clientId")}>
                <Mono>{client.clientId}</Mono>
              </DetailRow>
              <DetailRow label={t("clients.columns.permissions")}>
                {client.firstParty ? (
                  t("clients.fromUser")
                ) : (
                  <HeldRights permissions={client.scopes} />
                )}
              </DetailRow>
              <DetailRow label={t("clients.columns.created")}>
                <Ago at={client.createdAt} className="" />
              </DetailRow>
            </>
          ),
        })}
      />
      <CreateClientDialog
        open={creating}
        onOpenChange={setCreating}
        onCreated={setCreated}
      />
      <SecretDialog
        credentials={created}
        onClose={() => {
          const clientId = created?.clientId;
          setCreated(null);
          if (clientId !== undefined) openClient(clientId);
        }}
      />
      {secret.dialogs}
    </ListPage>
  );
}

/** A machine client needs a name and its permissions; the secret comes back once. */
function CreateClientDialog({
  open,
  onOpenChange,
  onCreated,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onCreated: (credentials: OAuthClientCredentials) => void;
}) {
  const { t } = useTranslation("web");
  const client = useQueryClient();
  const [name, setName] = useState("");
  const [scopes, setScopes] = useState<string[]>([]);
  useOnOpen(open, () => {
    setName("");
    setScopes([]);
  });
  const create = useOauthClientCreate({
    mutation: {
      onSettled: () =>
        invalidatePaths(client, [getOauthClientListQueryKey()[0]]),
    },
  });
  const send = useSend(create.mutateAsync, {
    onDone: (answer) => onCreated(answer.data),
  });

  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      size="wide"
      title={t("clients.create.title")}
      description={t("clients.create.description")}
      submitLabel={t("clients.create.title")}
      onSubmit={() => send({ data: { name: name.trim(), scopes } })}
      problems={{
        name: name.trim() === "" ? t("forms.required") : undefined,
        scopes: scopes.length === 0 ? t("access.pick") : undefined,
      }}
    >
      <CheckedField
        name="name"
        label={t("clients.form.name")}
        hint={t("clients.form.nameHint")}
      >
        {(control) => (
          <Input
            {...control}
            value={name}
            placeholder={t("clients.form.namePlaceholder")}
            onChange={(event) => setName(event.target.value)}
          />
        )}
      </CheckedField>
      <CheckedField name="scopes" label={t("access.title")}>
        {(control) => (
          <PermissionPicker {...control} value={scopes} onChange={setScopes} />
        )}
      </CheckedField>
    </ActionDialog>
  );
}

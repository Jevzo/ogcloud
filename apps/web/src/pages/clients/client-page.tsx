import type {
  OAuthClientView,
  UpdateOAuthClientRequest,
} from "@ogcloud/api-client";
import {
  getOauthClientListQueryKey,
  useOauthClientList,
  useOauthClientUpdate,
} from "@ogcloud/api-client/react";
import { OauthClientUpdateBody } from "@ogcloud/api-client/zod";
import { Card, Note, PageHeader, Value } from "@ogcloud/ui";
import { useParams } from "@tanstack/react-router";
import { Lock, Plug } from "lucide-react";
import { useTranslation } from "react-i18next";
import { z } from "zod";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import { EditorPage, RecordEditor, useListSave } from "../../editing.tsx";
import { contractSchema, useSettingsForm } from "../../form.tsx";
import { IdentityCard } from "../../identity-card.tsx";
import { PageColumns } from "../../page-columns.tsx";
import { useIsOwner } from "../../permissions.ts";
import { placeholderClient } from "../../placeholders.ts";
import { PermissionsCard } from "../roles/permission-picker.tsx";
import { ClientBadge, useDeleteClient } from "./client-look.tsx";
import { TokenAddress, useRotateSecret } from "./secret-dialog.tsx";

type ClientSettings = Pick<UpdateOAuthClientRequest, "name" | "scopes">;

const SettingsForm = contractSchema<{ settings: ClientSettings }>(
  z.object({
    settings: OauthClientUpdateBody.pick({ name: true, scopes: true }),
  }),
);

/** One OAuth client: a machine client's name and permissions, edited by owners, or one of OgCloud's own apps. */
export function ClientPage() {
  const { clientId } = useParams({ from: "/app/clients/$clientId" });
  const clients = useOauthClientList();
  const client = clients.data?.data.find(
    (candidate) => candidate.clientId === clientId,
  );

  return (
    <DetailPage
      area="clients"
      icon={Plug}
      query={clients}
      subject={client}
      placeholder={placeholderClient}
      idOf={(shown) => shown.clientId}
    >
      {(shown) =>
        shown.firstParty ? (
          <AppClient client={shown} />
        ) : (
          <ClientEditor client={shown} />
        )
      }
    </DetailPage>
  );
}

/** One of OgCloud's own apps, which has nothing to change. */
function AppClient({ client }: { client: OAuthClientView }) {
  const { t } = useTranslation("web");
  return (
    <EditorPage>
      <PageHeader
        title={<Value>{client.name}</Value>}
        badges={<ClientBadge client={client} />}
      />
      <PageColumns aside={<ClientIdentity client={client} />}>
        <Note tone="info" icon={Lock}>
          {t("clients.detail.firstPartyNote")}
        </Note>
      </PageColumns>
    </EditorPage>
  );
}

function ClientIdentity({ client }: { client: OAuthClientView }) {
  const { t } = useTranslation("web");
  return (
    <IdentityCard
      label={t("clients.columns.clientId")}
      id={client.clientId}
      createdAt={client.createdAt}
    />
  );
}

function ClientEditor({ client }: { client: OAuthClientView }) {
  const { t } = useTranslation("web");
  const canWrite = useIsOwner();
  const update = useOauthClientUpdate();
  const secret = useRotateSecret();
  const remove = useDeleteClient(useLeaveDeleted("/clients"));
  const outcome = useListSave<OAuthClientView>(
    getOauthClientListQueryKey(),
    ({ clientId }) => clientId === client.clientId,
  );

  const { form, changes, saving } = useSettingsForm({
    view: client,
    settingsOf: ({ name, scopes }) => ({ name, scopes }),
    schema: SettingsForm,
    save: (settings, base) =>
      update.mutateAsync({
        clientId: base.clientId,
        data: { ...settings, version: base.version },
      }),
    ...outcome,
  });

  return (
    <>
      <RecordEditor
        title={client.name}
        badges={<ClientBadge client={client} />}
        record={client}
        actions={canWrite ? [[secret.itemFor(client)]] : []}
        remove={remove}
        form={form}
        canWrite={canWrite}
        readOnlyNote={t("clients.detail.ownerOnly")}
        changes={changes}
        saving={saving}
        aside={
          <>
            <ClientIdentity client={client} />
            <Card title={t("clients.tokens.title")}>
              <TokenAddress hint={t("clients.tokens.hint")} />
            </Card>
          </>
        }
      >
        <Card title={t("clients.form.basics")}>
          <form.AppField name="settings.name">
            {(field) => <field.TextField label={t("clients.form.name")} />}
          </form.AppField>
        </Card>
        <form.Field name="settings.scopes">
          {(field) => (
            <PermissionsCard
              value={field.state.value}
              onChange={field.handleChange}
              disabled={!canWrite}
            />
          )}
        </form.Field>
      </RecordEditor>
      {secret.dialogs}
    </>
  );
}

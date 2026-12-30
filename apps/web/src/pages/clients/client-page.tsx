import type {
  OAuthClientCredentials,
  OAuthClientView,
  UpdateOAuthClientRequest,
} from "@ogcloud/api-client";
import {
  getOauthClientListQueryKey,
  useOauthClientList,
  useOauthClientRotateSecret,
  useOauthClientUpdate,
} from "@ogcloud/api-client/react";
import { OauthClientUpdateBody } from "@ogcloud/api-client/zod";
import { Button, Card, ConfirmDialog } from "@ogcloud/ui";
import { useParams } from "@tanstack/react-router";
import { KeyRound, Plug } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { z } from "zod";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import { RecordEditor, useListSave } from "../../editing.tsx";
import { useSend } from "../../errors.ts";
import { contractSchema, useSettingsForm } from "../../form.tsx";
import { IdentityCard } from "../../identity-card.tsx";
import { useIsOwner } from "../../permissions.ts";
import { placeholderClient } from "../../placeholders.ts";
import { PermissionsCard } from "../roles/permission-picker.tsx";
import { ClientBadge, useDeleteClient } from "./client-look.tsx";
import { SecretDialog } from "./secret-dialog.tsx";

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
      {(shown) => <ClientEditor client={shown} />}
    </DetailPage>
  );
}

function ClientEditor({ client }: { client: OAuthClientView }) {
  const { t } = useTranslation("web");
  const isOwner = useIsOwner();
  const canWrite = isOwner && !client.firstParty;
  const [rotating, setRotating] = useState(false);
  const [rotated, setRotated] = useState<OAuthClientCredentials | null>(null);
  const update = useOauthClientUpdate();
  const rotate = useSend(useOauthClientRotateSecret().mutateAsync, {
    onDone: (answer) => setRotated(answer.data),
  });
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
        actions={
          canWrite ? (
            <Button icon={KeyRound} onClick={() => setRotating(true)}>
              {t("clients.detail.rotate")}
            </Button>
          ) : null
        }
        remove={remove}
        form={form}
        canWrite={canWrite}
        readOnlyNote={
          client.firstParty
            ? t("clients.detail.firstPartyNote")
            : t("clients.detail.ownerOnly")
        }
        changes={changes}
        saving={saving}
        aside={
          <IdentityCard
            label={t("clients.columns.clientId")}
            id={client.clientId}
            createdAt={client.createdAt}
          />
        }
      >
        <Card title={t("clients.form.basics")}>
          <form.AppField name="settings.name">
            {(field) => <field.TextField label={t("clients.form.name")} />}
          </form.AppField>
        </Card>
        {client.firstParty ? null : (
          <form.Field name="settings.scopes">
            {(field) => (
              <PermissionsCard
                value={field.state.value}
                onChange={field.handleChange}
                disabled={!canWrite}
              />
            )}
          </form.Field>
        )}
      </RecordEditor>
      <ConfirmDialog
        open={rotating}
        onOpenChange={setRotating}
        title={t("clients.detail.rotateTitle", { name: client.name })}
        description={t("clients.detail.rotateDescription")}
        confirmLabel={t("clients.detail.rotate")}
        // The old secret stops working at once, which cannot be undone (D-0210).
        typedName={client.name}
        onConfirm={() => rotate({ clientId: client.clientId })}
      />
      <SecretDialog credentials={rotated} onClose={() => setRotated(null)} />
    </>
  );
}

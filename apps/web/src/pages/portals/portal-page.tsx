import type { PortalSettings, PortalView } from "@ogcloud/api-client";
import {
  getPortalGetQueryKey,
  getPortalListQueryKey,
  usePortalGet,
  usePortalUpdate,
} from "@ogcloud/api-client/react";
import { PortalUpdateBody } from "@ogcloud/api-client/zod";
import { Card, CopyField, PageHeader, Value } from "@ogcloud/ui";
import { useParams } from "@tanstack/react-router";
import { DoorOpen } from "lucide-react";
import { useTranslation } from "react-i18next";
import { z } from "zod";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import { DetailRow, Details } from "../../details.tsx";
import { EditorForm, EditorPage, useDetailSave } from "../../editing.tsx";
import { contractSchema, useViewSettingsForm } from "../../form.tsx";
import { IdentityCard } from "../../identity-card.tsx";
import { MoreMenu } from "../../more-menu.tsx";
import { useCan } from "../../permissions.ts";
import { placeholderPortal } from "../../placeholders.ts";
import { useBackendGroupIds } from "../groups/group-ids.ts";
import { GroupLink } from "../groups/group-status.tsx";
import { StrategySelect } from "../network/strategy-select.tsx";
import { useDeletePortal } from "./portal-delete.tsx";
import { blocksOf, PortalPreview, placeOf } from "./portal-look.tsx";

const SettingsForm = contractSchema<{ settings: PortalSettings }>(
  z.object({ settings: PortalUpdateBody.shape.settings }),
);

/** One portal's page: its name and where it leads, edited in place; its shape is drawn in game (D-0361). */
export function PortalPage() {
  const { portalId } = useParams({ from: "/app/portals/$portalId" });
  const portal = usePortalGet(portalId);
  return (
    <DetailPage
      area="portals"
      icon={DoorOpen}
      query={portal}
      subject={portal.data?.data}
      placeholder={placeholderPortal}
      idOf={({ id }) => id}
    >
      {(view) => <PortalEditor view={view} />}
    </DetailPage>
  );
}

function PortalEditor({ view }: { view: PortalView }) {
  const { t } = useTranslation("web");
  const canWrite = useCan("portals:write");
  const groupIds = useBackendGroupIds();
  const update = usePortalUpdate();
  const outcome = useDetailSave<PortalView>(
    getPortalGetQueryKey(view.id),
    getPortalListQueryKey()[0],
  );
  const remove = useDeletePortal(useLeaveDeleted("/portals"));
  const { form, ...edits } = useViewSettingsForm({
    view,
    schema: SettingsForm,
    save: (data, { id }) => update.mutateAsync({ id, data }),
    ...outcome,
  });
  const { name } = view.settings;

  return (
    <EditorPage>
      <PageHeader
        title={<Value>{name}</Value>}
        actions={
          canWrite ? <MoreMenu groups={[[remove.itemFor(view)]]} /> : undefined
        }
      />
      <EditorForm
        {...edits}
        form={form}
        canWrite={canWrite}
        aside={
          <>
            <ShapeCard view={view} />
            <IdentityCard label={t("portals.detail.id")} id={view.id} />
          </>
        }
      >
        <Card title={t("portals.form.title")}>
          <div className="flex flex-col gap-3">
            <form.AppField name="settings.name">
              {(field) => (
                <field.TextField
                  mono
                  label={t("portals.form.name")}
                  hint={t("portals.form.nameHint")}
                />
              )}
            </form.AppField>
            <div className="grid grid-cols-2 gap-4">
              <form.AppField name="settings.targetGroupId">
                {(field) => (
                  <field.SelectField
                    label={t("portals.form.target")}
                    hint={t("portals.form.targetHint")}
                    options={groupIds.map((id) => ({ value: id, label: id }))}
                  />
                )}
              </form.AppField>
              <form.Field name="settings.routingStrategy">
                {(field) => (
                  <StrategySelect
                    value={field.state.value}
                    onValueChange={field.handleChange}
                  />
                )}
              </form.Field>
            </div>
          </div>
        </Card>
        {canWrite ? <InGameCard name={name} /> : null}
      </EditorForm>
      {remove.dialog}
    </EditorPage>
  );
}

function ShapeCard({ view: { place, groupId } }: { view: PortalView }) {
  const { t } = useTranslation("web");
  return (
    <Card title={t("portals.shape.title")}>
      <div className="flex flex-col gap-4">
        <PortalPreview place={place} />
        <p className="text-small text-text-3">
          {t(`portals.shape.kind.${place.kind}`)}
        </p>
        <Details>
          <DetailRow label={t("portals.shape.sizeLabel")}>
            {t("portals.shape.size", {
              width: place.rows[0]?.length ?? 0,
              height: place.rows.length,
              blocks: t("portals.shape.blocks", { count: blocksOf(place) }),
            })}
          </DetailRow>
          <DetailRow label={t("portals.columns.location")}>
            <span className="font-mono text-mono">{placeOf(place)}</span>
          </DetailRow>
          <DetailRow label={t("portals.columns.group")}>
            <GroupLink id={groupId} />
          </DetailRow>
        </Details>
      </div>
    </Card>
  );
}

/** What only somebody who stands before the portal can do, as the commands to copy. */
function InGameCard({ name }: { name: string }) {
  const { t } = useTranslation("web");
  return (
    <Card title={t("portals.game.title")}>
      <div className="flex flex-col gap-3">
        <p className="text-small text-text-3">{t("portals.game.hint")}</p>
        <div className="flex flex-col gap-3">
          {(["teleport", "edit"] as const).map((command) => (
            <div key={command} className="flex flex-col gap-1.5">
              <span className="font-label">{t(`portals.game.${command}`)}</span>
              <CopyField
                value={`/ogcloud portal ${command} ${name}`}
                label={t(`portals.game.${command}`)}
              />
            </div>
          ))}
        </div>
      </div>
    </Card>
  );
}

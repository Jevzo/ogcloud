import type {
  PunishmentTemplateSettings,
  PunishmentTemplateView,
} from "@ogcloud/api-client";
import {
  getPunishmentTemplateGetQueryKey,
  getPunishmentTemplateListQueryKey,
  usePunishmentTemplateGet,
  usePunishmentTemplateUpdate,
} from "@ogcloud/api-client/react";
import { PunishmentTemplateUpdateBody } from "@ogcloud/api-client/zod";
import { useParams } from "@tanstack/react-router";
import { ScrollText } from "lucide-react";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import { RecordEditor, useRecordForm } from "../../editing.tsx";
import { settingsSchema } from "../../form.tsx";
import { LookCard } from "../../look-card.tsx";
import { useCan } from "../../permissions.ts";
import { placeholderPunishmentTemplate } from "../../placeholders.ts";
import { TemplateFields } from "./template-fields.tsx";
import { TemplateText, useDeleteTemplate } from "./template-look.tsx";

const SettingsForm = settingsSchema<PunishmentTemplateSettings>(
  PunishmentTemplateUpdateBody,
);

/** One template's page, edited in place; what was given by it before stays as it was. */
export function TemplatePage() {
  const { templateId } = useParams({
    from: "/app/moderation/templates/$templateId",
  });
  const template = usePunishmentTemplateGet(templateId);
  return (
    <DetailPage
      area="moderation"
      icon={ScrollText}
      query={template}
      subject={template.data?.data}
      placeholder={placeholderPunishmentTemplate}
      idOf={({ id }) => id}
    >
      {(view) => <TemplateEditor view={view} />}
    </DetailPage>
  );
}

function TemplateEditor({ view }: { view: PunishmentTemplateView }) {
  const canWrite = useCan("moderation:configure");
  const update = usePunishmentTemplateUpdate();
  const remove = useDeleteTemplate(useLeaveDeleted("/moderation"));
  const { form, ...edits } = useRecordForm({
    view,
    schema: SettingsForm,
    save: (data, { id }) => update.mutateAsync({ id, data }),
    queryKey: getPunishmentTemplateGetQueryKey(view.id),
    listPath: getPunishmentTemplateListQueryKey()[0],
  });

  return (
    <RecordEditor
      title={view.settings.name}
      record={view}
      remove={remove}
      {...edits}
      form={form}
      canWrite={canWrite}
      aside={
        <LookCard>
          <form.Subscribe selector={(state) => state.values.settings}>
            {(settings) => <TemplateText settings={settings} />}
          </form.Subscribe>
        </LookCard>
      }
    >
      <TemplateFields form={form} fields="settings" />
    </RecordEditor>
  );
}

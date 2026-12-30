import type { PunishmentTemplateSettings } from "@ogcloud/api-client";
import {
  getPunishmentTemplateListQueryKey,
  usePunishmentTemplateCreate,
} from "@ogcloud/api-client/react";
import { PunishmentTemplateCreateBody } from "@ogcloud/api-client/zod";
import { useStore } from "@tanstack/react-form";
import { useNavigate } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { CreatePage, useCreateForm } from "../../editing.tsx";
import { contractSchema } from "../../form.tsx";
import { LookCard } from "../../look-card.tsx";
import { FIRST_STEP } from "./steps-field.tsx";
import { TemplateFields } from "./template-fields.tsx";
import { TemplateText } from "./template-look.tsx";

const CreateForm = contractSchema<{ settings: PunishmentTemplateSettings }>(
  PunishmentTemplateCreateBody,
);
const NEW_TEMPLATE: PunishmentTemplateSettings = {
  name: "",
  kind: "MUTE",
  message: null,
  steps: [FIRST_STEP],
};

/** One more reason to punish somebody, with how and for how long. */
export function TemplateCreatePage() {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const { mutateAsync } = usePunishmentTemplateCreate();
  const { form, ...state } = useCreateForm({
    empty: NEW_TEMPLATE,
    schema: CreateForm,
    create: (settings) => mutateAsync({ data: { settings } }),
    listPath: getPunishmentTemplateListQueryKey()[0],
    done: ({ data }) => t("editing.created", { name: data.settings.name }),
    onCreated: ({ data: { id } }) =>
      void navigate({
        to: "/moderation/templates/$templateId",
        params: { templateId: id },
        ignoreBlocker: true,
      }),
  });
  const settings = useStore(form.store, (state) => state.values.settings);

  return (
    <CreatePage
      title={t("moderation.templates.createTitle")}
      {...state}
      form={form}
      submitLabel={t("moderation.templates.create")}
      onCancel={() => void navigate({ to: "/moderation" })}
      aside={
        <LookCard>
          <TemplateText settings={settings} />
        </LookCard>
      }
    >
      <TemplateFields form={form} fields="settings" />
    </CreatePage>
  );
}

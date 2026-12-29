import type { PunishmentTemplateSettings } from "@ogcloud/api-client";
import {
  getPunishmentTemplateListQueryKey,
  usePunishmentTemplateCreate,
} from "@ogcloud/api-client/react";
import { PunishmentTemplateCreateBody } from "@ogcloud/api-client/zod";
import { useToast } from "@ogcloud/ui";
import { useStore } from "@tanstack/react-form";
import { useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { CreatePage } from "../../editing.tsx";
import { useFailureToast } from "../../errors.ts";
import { contractSchema, countChanges, useAppForm } from "../../form.tsx";
import { LookCard } from "../../look-card.tsx";
import { invalidatePaths } from "../../queries.ts";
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
  const toast = useToast();
  const failed = useFailureToast();
  const navigate = useNavigate();
  const client = useQueryClient();
  const create = usePunishmentTemplateCreate({
    mutation: {
      onSettled: () =>
        invalidatePaths(client, [getPunishmentTemplateListQueryKey()[0]]),
    },
  });
  const form = useAppForm({
    defaultValues: { settings: NEW_TEMPLATE },
    validators: { onChange: CreateForm },
    // As in useSettingsForm: creating waits for a text check that is still running.
    canSubmitWhenInvalid: true,
    onSubmit: ({ value }) =>
      create.mutateAsync({ data: value }).then(() => {
        toast({ message: t("moderation.templates.created") });
        void navigate({ to: "/moderation", ignoreBlocker: true });
      }, failed),
  });
  const submitting = useStore(form.store, (state) => state.isSubmitting);
  const settings = useStore(form.store, (state) => state.values.settings);

  return (
    <CreatePage
      title={t("moderation.templates.createTitle")}
      form={form}
      filled={() => countChanges(NEW_TEMPLATE, form.state.values.settings) > 0}
      submitting={submitting}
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

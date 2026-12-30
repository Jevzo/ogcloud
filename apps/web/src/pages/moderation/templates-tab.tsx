import type { PunishmentTemplateView } from "@ogcloud/api-client";
import { usePunishmentTemplateList } from "@ogcloud/api-client/react";
import { Card, columnsFor } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { ScrollText } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { DetailRow } from "../../details.tsx";
import { RECORD_LINK } from "../../links.tsx";
import { inFull } from "../../paged.ts";
import { placeholderPunishmentTemplate } from "../../placeholders.ts";
import { RecordTable } from "../../record-list.tsx";
import type { SettingsTabProps } from "./moderation-page.tsx";
import { PunishmentKindBadge } from "./punishment-look.tsx";
import {
  TemplateText,
  useDeleteTemplate,
  useStepsText,
} from "./template-look.tsx";

const columns = columnsFor<PunishmentTemplateView>();

/** What moderators choose from: for what, how, and how long each time. */
export function TemplatesTab({ createButton, canConfigure }: SettingsTabProps) {
  const { t } = useTranslation("web");
  const templates = usePunishmentTemplateList();
  const stepsText = useStepsText();
  const remove = useDeleteTemplate();

  const templateColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("settings.name", {
          header: () => t("moderation.templates.name"),
          cell: ({ row: { original } }) => (
            <Link
              to="/moderation/templates/$templateId"
              params={{ templateId: original.id }}
              className={RECORD_LINK}
            >
              {original.settings.name}
            </Link>
          ),
        }),
        columns.accessor("settings.kind", {
          header: () => t("punishments.columns.kind"),
          cell: (cell) => <PunishmentKindBadge kind={cell.getValue()} />,
        }),
        columns.accessor((row) => stepsText(row.settings), {
          id: "steps",
          header: () => t("moderation.templates.steps"),
          meta: { text: "rest" },
          enableSorting: false,
        }),
        columns.accessor((row) => row.settings.message != null, {
          id: "text",
          header: () => t("moderation.templates.text"),
          cell: (cell) => (
            <span className="text-text-2">
              {t(
                cell.getValue()
                  ? "moderation.templates.ownText"
                  : "moderation.templates.networkText",
              )}
            </span>
          ),
        }),
      ]),
    [t, stepsText],
  );

  return (
    <Card flush>
      <RecordTable
        label={t("moderation.tabs.templates")}
        list={inFull(templates)}
        columns={templateColumns}
        getRowId={({ id }) => id}
        placeholder={placeholderPunishmentTemplate}
        empty={{
          icon: ScrollText,
          title: t("moderation.templates.empty"),
          description: t("moderation.templates.emptyDescription"),
          action: createButton,
        }}
        page={({ id }) => ({
          to: "/moderation/templates/$templateId",
          params: { templateId: id },
        })}
        remove={canConfigure ? remove : undefined}
        drawer={({ settings }) => ({
          title: settings.name,
          badges: <PunishmentKindBadge kind={settings.kind} />,
          picture: <TemplateText settings={settings} />,
          facts: (
            <DetailRow label={t("moderation.templates.steps")}>
              {stepsText(settings)}
            </DetailRow>
          ),
        })}
      />
    </Card>
  );
}

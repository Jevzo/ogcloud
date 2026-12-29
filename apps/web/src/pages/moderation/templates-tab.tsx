import type { PunishmentTemplateView } from "@ogcloud/api-client";
import { usePunishmentTemplateList } from "@ogcloud/api-client/react";
import { columnsFor } from "@ogcloud/ui";
import { Link, useNavigate } from "@tanstack/react-router";
import { ScrollText } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { RECORD_LINK } from "../../columns.tsx";
import { DetailRow } from "../../details.tsx";
import { placeholderPunishmentTemplate } from "../../placeholders.ts";
import { PunishmentKindBadge } from "./punishment-look.tsx";
import { RecordsTab } from "./records-tab.tsx";
import {
  TemplateText,
  useDeleteTemplate,
  useStepsText,
} from "./template-look.tsx";

const columns = columnsFor<PunishmentTemplateView>();

/** What moderators choose from: for what, how, and how long each time. */
export function TemplatesTab() {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const templates = usePunishmentTemplateList();
  const stepsText = useStepsText();
  const remove = useDeleteTemplate();
  const open = (id: string) =>
    void navigate({
      to: "/moderation/templates/$templateId",
      params: { templateId: id },
    });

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
    <RecordsTab
      label={t("moderation.tabs.templates")}
      icon={ScrollText}
      records={templates}
      columns={templateColumns}
      placeholder={placeholderPunishmentTemplate}
      empty={t("moderation.templates.empty")}
      emptyDescription={t("moderation.templates.emptyDescription")}
      remove={remove}
      onOpenPage={open}
      badges={({ settings }) => <PunishmentKindBadge kind={settings.kind} />}
      picture={({ settings }) => <TemplateText settings={settings} />}
    >
      {({ settings }) => (
        <DetailRow label={t("moderation.templates.steps")}>
          {stepsText(settings)}
        </DetailRow>
      )}
    </RecordsTab>
  );
}

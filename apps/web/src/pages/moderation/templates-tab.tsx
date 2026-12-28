import type { PunishmentTemplateView } from "@ogcloud/api-client";
import { usePunishmentTemplateList } from "@ogcloud/api-client/react";
import { Card, columnsFor, DataTable, EmptyState } from "@ogcloud/ui";
import { Link, useNavigate } from "@tanstack/react-router";
import { ArrowUpRight, ScrollText } from "lucide-react";
import { useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { RECORD_LINK } from "../../columns.tsx";
import { DetailRow } from "../../details.tsx";
import { loadFailure } from "../../errors.ts";
import { useHeld } from "../../held.ts";
import { useCan } from "../../permissions.ts";
import { placeholderPunishmentTemplate } from "../../placeholders.ts";
import { RecordDrawer } from "../../record-drawer.tsx";
import { PunishmentKindBadge } from "./punishment-look.tsx";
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
  const canConfigure = useCan("moderation:configure");
  const templates = usePunishmentTemplateList();
  const stepsText = useStepsText();
  const remove = useDeleteTemplate();
  const [opened, setOpened] = useState<string | null>(null);
  const rows = templates.data?.data ?? [];
  const current = rows.find(({ id }) => id === opened) ?? null;
  // The drawer slides out still showing what it showed.
  const shown = useHeld(current);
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
    <>
      <Card flush>
        <DataTable
          label={t("moderation.tabs.templates")}
          data={rows}
          failure={loadFailure(templates, t)}
          columns={templateColumns}
          getRowId={({ id }) => id}
          placeholder={placeholderPunishmentTemplate}
          actions={(row) => ({
            menu: [
              [
                {
                  label: t("actions.openPage"),
                  icon: ArrowUpRight,
                  onSelect: () => open(row.id),
                },
              ],
              ...(canConfigure ? [[remove.itemFor(row)]] : []),
            ],
          })}
          onRowOpen={({ id }) => setOpened(id)}
          loading={templates.isPending}
          empty={
            <EmptyState
              icon={ScrollText}
              title={t("moderation.templates.empty")}
              description={t("moderation.templates.emptyDescription")}
            />
          }
        />
      </Card>
      {shown === null ? null : (
        <RecordDrawer
          open={current !== null}
          title={shown.settings.name}
          badges={<PunishmentKindBadge kind={shown.settings.kind} />}
          onClose={() => setOpened(null)}
          onOpenPage={() => open(shown.id)}
          picture={<TemplateText settings={shown.settings} />}
        >
          <DetailRow label={t("moderation.templates.steps")}>
            {stepsText(shown.settings)}
          </DetailRow>
        </RecordDrawer>
      )}
      {remove.dialog}
    </>
  );
}

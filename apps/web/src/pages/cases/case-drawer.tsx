import type { CaseView } from "@ogcloud/api-client";
import { Button } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { DetailRow } from "../../details.tsx";
import { useHeld } from "../../held.ts";
import { RecordDrawer } from "../../record-drawer.tsx";
import type { useCaseActions } from "./case-actions.tsx";
import { CaseFacts } from "./case-facts.tsx";
import { CaseBadge, caseName } from "./case-look.tsx";

/** One case beside its list: what it is about, who has it, and the way in. */
export function CaseDrawer({
  view: current,
  onClose,
  onOpenPage,
  actions,
}: {
  view: CaseView | null;
  onClose: () => void;
  onOpenPage: (view: CaseView) => void;
  actions: ReturnType<typeof useCaseActions>;
}) {
  const { t } = useTranslation("web");
  const view = useHeld(current);
  if (view === null) return null;
  const take = actions.take(view);
  return (
    <RecordDrawer
      open={current !== null}
      title={caseName(view)}
      badges={<CaseBadge view={view} />}
      onClose={onClose}
      onOpenPage={() => onOpenPage(view)}
      actions={
        take === undefined ? null : (
          <Button
            icon={take.icon}
            onClick={take.onSelect}
            loading={actions.taking}
          >
            {take.label}
          </Button>
        )
      }
    >
      <DetailRow label={t("cases.columns.player")}>{view.playerName}</DetailRow>
      <DetailRow label={t("cases.columns.reasons")}>
        {view.reasons.join(", ")}
      </DetailRow>
      <DetailRow label={t("cases.columns.reports")}>{view.reports}</DetailRow>
      <CaseFacts view={view} />
    </RecordDrawer>
  );
}

import type { CaseDetailsView, CaseReportView } from "@ogcloud/api-client";
import {
  useCaseComment,
  useCaseDeleteComment,
  useCaseGet,
  usePlayerGet,
} from "@ogcloud/api-client/react";
import { caseCommentBodyTextMax } from "@ogcloud/api-client/zod";
import { Badge, Button, Card, Loading, PageHeader, Value } from "@ogcloud/ui";
import { Link, useParams } from "@tanstack/react-router";
import type { TFunction } from "i18next";
import { CircleCheck, CircleDashed, Flag, Gavel } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { RECORD_LINK } from "../../columns.tsx";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailFallback, isUnavailable } from "../../detail-page.tsx";
import { DetailRow, Details } from "../../details.tsx";
import { EditorPage, editorColumns } from "../../editing.tsx";
import { EventItem, EventsCard } from "../../event-item.tsx";
import { MoreMenu } from "../../more-menu.tsx";
import { useCan, useCanOpen } from "../../permissions.ts";
import { placeholderCaseDetails } from "../../placeholders.ts";
import { LIVE_REFRESH_MS, RUNNING_REFRESH_MS } from "../../timing.ts";
import { PlayerHistory } from "../moderation/player-history.tsx";
import { PlayerNotes } from "../moderation/player-notes.tsx";
import {
  StandingBadges,
  StandingNotes,
  useStanding,
} from "../moderation/player-standing.tsx";
import { PunishDialog } from "../moderation/punish-dialog.tsx";
import { usePunishmentActions } from "../moderation/punishment-actions.tsx";
import { usePunishmentRights } from "../moderation/punishment-rights.ts";
import { SecondAccounts } from "../moderation/second-accounts.tsx";
import { TeamTexts } from "../moderation/team-texts.tsx";
import { useCaseActions, useRereadCases } from "./case-actions.tsx";
import { CaseChat } from "./case-chat.tsx";
import { CaseFacts } from "./case-facts.tsx";
import { CaseFiles } from "./case-files.tsx";
import { CaseBadge, caseName, reportIcon } from "./case-look.tsx";

/** One case: what was reported, what was written before, what the team says, and what to do about it (D-0363). */
export function CasePage() {
  const { t } = useTranslation("web");
  const { caseId } = useParams({ from: "/app/cases/$caseId" });
  const query = useCaseGet(caseId, {
    query: {
      // The chat is collected within seconds after a report; everything else is told by an event.
      refetchInterval: ({ state: { data } }) =>
        data?.data.chatPending ? RUNNING_REFRESH_MS : false,
    },
  });
  const leave = useLeaveDeleted("/cases");
  const actions = useCaseActions(leave);
  const punishments = usePunishmentActions();
  const { kindsFor } = usePunishmentRights();
  const [punishing, setPunishing] = useState(false);
  const loading = query.data === undefined;
  const details = query.data?.data ?? placeholderCaseDetails;
  const { case: view, reports } = details;
  const known = usePlayerGet(view.playerUuid, {
    query: {
      enabled: useCan("players:read") && !loading,
      refetchInterval: LIVE_REFRESH_MS,
    },
  });
  const online = known.data?.data.session != null;
  // Not everybody may read who is online, and then the API decides whether there is somebody to kick or to join.
  const maybeOnline = known.data === undefined || online;
  const standing = useStanding(view.playerUuid, !loading);

  if (isUnavailable(query))
    return <DetailFallback area="cases" icon={Flag} query={query} />;

  const take = actions.take(view);
  const close = actions.close(view);
  const join = maybeOnline ? actions.join(view) : undefined;
  const others = actions.others(view);
  // Whoever punishes from here does so for this case, which only the one who has it can.
  const canPunish =
    close !== undefined && kindsFor({ online: maybeOnline }).length > 0;
  // One button for both, so whoever took the case by keyboard stands on the next step.
  const next = close ?? take;
  return (
    <Loading when={loading}>
      <EditorPage>
        <PageHeader
          title={<Value>{`${caseName(view)} ${view.playerName}`}</Value>}
          badges={
            <>
              <CaseBadge view={view} />
              <StandingBadges standing={standing} />
            </>
          }
          actions={
            loading ? undefined : (
              <>
                {others.length === 0 ? null : <MoreMenu groups={others} />}
                {join === undefined ? null : (
                  <Button
                    icon={join.icon}
                    onClick={join.onSelect}
                    loading={actions.joining}
                  >
                    {join.label}
                  </Button>
                )}
                {canPunish ? (
                  <Button icon={Gavel} onClick={() => setPunishing(true)}>
                    {t("players.actions.punish")}
                  </Button>
                ) : null}
                {next === undefined ? null : (
                  <Button
                    kind="primary"
                    icon={next.icon}
                    onClick={next.onSelect}
                    loading={actions.taking}
                  >
                    {next.label}
                  </Button>
                )}
              </>
            )
          }
        />
        <StandingNotes standing={standing} actions={punishments} />
        <div className={editorColumns}>
          <div className="flex min-w-0 flex-col gap-6">
            <Reports reports={reports} />
            <CaseChat details={details} />
            <CaseFiles details={details} loading={loading} />
            <Comments details={details} loading={loading} />
          </div>
          <div className="flex min-w-0 flex-col gap-6">
            <Card title={t("cases.facts.title")}>
              <Details>
                <DetailRow label={t("cases.columns.player")}>
                  <PlayerLink uuid={view.playerUuid} name={view.playerName} />
                </DetailRow>
                {known.data === undefined ? null : (
                  <DetailRow label={t("cases.facts.now")}>
                    {online ? (
                      <Badge tone="success" icon={CircleCheck}>
                        {t("players.detail.onlineNow")}
                      </Badge>
                    ) : (
                      <Badge tone="neutral" icon={CircleDashed}>
                        {t("players.detail.offline")}
                      </Badge>
                    )}
                  </DetailRow>
                )}
                <CaseFacts view={view} />
              </Details>
            </Card>
            <PlayerHistory
              uuid={view.playerUuid}
              name={view.playerName}
              enabled={!loading}
              actions={punishments}
              caseId={view.id}
            />
            <SecondAccounts uuid={view.playerUuid} enabled={!loading} />
            <PlayerNotes uuid={view.playerUuid} enabled={!loading} readOnly />
          </div>
        </div>
        <PunishDialog
          open={punishing}
          onOpenChange={setPunishing}
          player={{
            uuid: view.playerUuid,
            name: view.playerName,
            online: maybeOnline,
          }}
          onPunished={() => actions.askToClose(view, "PUNISHED")}
        />
        {actions.dialogs}
        {punishments.dialogs}
      </EditorPage>
    </Loading>
  );
}

/** Who reported them, or what the chat filter held back. */
function sourceOf(
  { heldBack, pluginGroup, reporterName }: CaseReportView,
  t: TFunction<"web">,
): string {
  if (heldBack != null) return t("cases.reports.heldBack", { text: heldBack });
  if (pluginGroup != null)
    return t("cases.reports.byPlugin", { group: pluginGroup });
  return t("cases.reports.by", {
    name: reporterName ?? t("punishments.erased"),
  });
}

/** Who reported them and what for, the newest first. */
function Reports({ reports }: Pick<CaseDetailsView, "reports">) {
  const { t } = useTranslation("web");
  return (
    <EventsCard
      title={t("cases.columns.reports")}
      empty={t("cases.reports.none")}
      all={null}
    >
      {reports.toReversed().map((report) => (
        <EventItem
          key={report.id}
          icon={reportIcon(report)}
          tint="bg-warning-soft text-warning"
          title={report.reason}
          detail={sourceOf(report, t)}
          at={report.reportedAt}
        />
      ))}
    </EventsCard>
  );
}

/** What the team wrote about this case, also once it is closed. */
function Comments({
  details,
  loading,
}: {
  details: CaseDetailsView;
  loading: boolean;
}) {
  const canWrite = useCan("moderation:write");
  const reread = useRereadCases();
  const create = useCaseComment({ mutation: { onSettled: reread } });
  const remove = useCaseDeleteComment({ mutation: { onSettled: reread } });
  const { id } = details.case;
  return (
    <TeamTexts
      area="comments"
      texts={details.comments.toReversed()}
      loading={loading}
      edit={
        canWrite
          ? {
              longest: caseCommentBodyTextMax,
              add: (text) => create.mutateAsync({ id, data: { text } }),
              remove: (comment) => remove.mutateAsync({ id, comment }),
            }
          : undefined
      }
    />
  );
}

/** Whom the case is about, leading to their page for those who may open it. */
function PlayerLink({ uuid, name }: { uuid: string; name: string }) {
  return useCanOpen("/players") ? (
    <Link
      to="/players/$playerId"
      params={{ playerId: uuid }}
      className={RECORD_LINK}
    >
      {name}
    </Link>
  ) : (
    name
  );
}

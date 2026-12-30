import type {
  CaseDetailsView,
  CaseReportView,
  PlayerView,
  PunishmentView,
} from "@ogcloud/api-client";
import {
  useCaseComment,
  useCaseDeleteComment,
  useCaseGet,
  usePlayerGet,
} from "@ogcloud/api-client/react";
import { caseCommentBodyTextMax } from "@ogcloud/api-client/zod";
import {
  Button,
  Card,
  Loading,
  MoreMenu,
  PageHeader,
  Value,
} from "@ogcloud/ui";
import { useParams } from "@tanstack/react-router";
import { Flag } from "lucide-react";
import { Trans, useTranslation } from "react-i18next";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import { DetailRow, Details, Unknown } from "../../details.tsx";
import { EditorPage } from "../../editing.tsx";
import { EventItem, EventsCard } from "../../event-item.tsx";
import { GroupLink, PlayerLink, ServerLink } from "../../links.tsx";
import { PageColumns } from "../../page-columns.tsx";
import { useCan } from "../../permissions.ts";
import { placeholderCaseDetails } from "../../placeholders.ts";
import { LIVE_REFRESH_MS, RUNNING_REFRESH_MS } from "../../timing.ts";
import { PlayerHistory } from "../moderation/player-history.tsx";
import { PlayerNotes } from "../moderation/player-notes.tsx";
import {
  StandingBadges,
  StandingNotes,
  useStanding,
} from "../moderation/player-standing.tsx";
import { usePunishmentActions } from "../moderation/punishment-actions.tsx";
import { SecondAccounts } from "../moderation/second-accounts.tsx";
import { TeamTexts } from "../moderation/team-texts.tsx";
import { OnlineBadge } from "../players/online-badge.tsx";
import { useServerName } from "../servers/server-names.ts";
import { useCaseActions, useRereadCases } from "./case-actions.tsx";
import { CaseChat } from "./case-chat.tsx";
import { CaseFacts } from "./case-facts.tsx";
import { CaseFiles } from "./case-files.tsx";
import { CaseBadge, caseName, reportIcon } from "./case-look.tsx";

/** One case: what was reported, what was written before, what the team says, and what to do about it (D-0363). */
export function CasePage() {
  const { caseId } = useParams({ from: "/app/cases/$caseId" });
  const query = useCaseGet(caseId, {
    query: {
      // The chat is collected within seconds after a report; everything else is told by an event.
      refetchInterval: ({ state: { data } }) =>
        data?.data.chatPending ? RUNNING_REFRESH_MS : false,
    },
  });
  const details = query.data?.data;
  const standing = useStanding(
    details?.case.playerUuid ?? "",
    details !== undefined,
  );
  return (
    <DetailPage
      area="cases"
      icon={Flag}
      query={query}
      subject={details}
      waits={details !== undefined && standing === undefined}
      placeholder={placeholderCaseDetails}
      idOf={(details) => details.case.id}
    >
      {(shown, loading) => (
        <CaseView details={shown} loading={loading} standing={standing} />
      )}
    </DetailPage>
  );
}

interface CaseViewProps {
  details: CaseDetailsView;
  loading: boolean;
}

function CaseView({
  details,
  loading,
  standing,
}: CaseViewProps & { standing: PunishmentView[] | undefined }) {
  const { t } = useTranslation("web");
  const leave = useLeaveDeleted("/cases");
  const actions = useCaseActions(leave);
  const punishments = usePunishmentActions();
  const { case: view, reports } = details;
  const canReadPlayers = useCan("players:read");
  const known = usePlayerGet(view.playerUuid, {
    query: {
      enabled: canReadPlayers && !loading,
      refetchInterval: LIVE_REFRESH_MS,
    },
  });
  // Not everybody may read who is online, and then the API decides whether there is somebody to kick or to join.
  const maybeOnline =
    known.data === undefined || known.data.data.session != null;

  // One button for both, so whoever took the case by keyboard stands on the next step.
  const next = actions.next(view);
  const beside = [
    maybeOnline ? actions.join(view) : undefined,
    actions.punish(view, maybeOnline),
  ].filter((action) => action !== undefined);
  return (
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
              <MoreMenu groups={actions.others(view)} />
              {beside.map(({ label, icon, onSelect }) => (
                <Button key={label} icon={icon} onClick={onSelect}>
                  {label}
                </Button>
              ))}
              {next === undefined ? null : (
                <Button kind="primary" icon={next.icon} onClick={next.onSelect}>
                  {next.label}
                </Button>
              )}
            </>
          )
        }
      />
      <StandingNotes standing={standing} actions={punishments} />
      <PageColumns
        aside={
          <>
            <Card title={t("cases.facts.title")}>
              <Details>
                <DetailRow label={t("cases.columns.player")}>
                  <PlayerLink uuid={view.playerUuid}>
                    {view.playerName}
                  </PlayerLink>
                </DetailRow>
                {canReadPlayers ? (
                  <DetailRow label={t("cases.facts.now")}>
                    <RightNow
                      player={known.data?.data}
                      failed={known.isError}
                    />
                  </DetailRow>
                ) : null}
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
          </>
        }
      >
        <Reports reports={reports} />
        <CaseChat details={details} />
        <CaseFiles details={details} loading={loading} />
        <Comments details={details} loading={loading} />
      </PageColumns>
      {actions.dialogs}
      {punishments.dialogs}
    </EditorPage>
  );
}

/** Whether the player is on the network, and on which server, where "Join player" leads. */
function RightNow({
  player,
  failed,
}: {
  player: PlayerView | undefined;
  failed: boolean;
}) {
  const serverName = useServerName();
  if (player === undefined && failed) return <Unknown />;
  const session = player?.session;
  return (
    <Loading inline when={player === undefined}>
      <span className="inline-flex flex-wrap items-center gap-x-2">
        <OnlineBadge online={session != null} />
        {session?.serverId == null ? null : (
          <ServerLink id={session.serverId}>
            {serverName(session.serverId)}
          </ServerLink>
        )}
      </span>
    </Loading>
  );
}

/** Who reported them, or what the chat filter held back. */
function ReportSource({ report }: { report: CaseReportView }) {
  const { t } = useTranslation("web");
  const { heldBack, pluginGroup, reporterName, reporterUuid } = report;
  if (heldBack != null) return t("cases.reports.heldBack", { text: heldBack });
  if (pluginGroup != null)
    return (
      <Trans
        t={t}
        i18nKey="cases.reports.byPlugin"
        components={{ group: <GroupLink id={pluginGroup} /> }}
      />
    );
  return (
    <Trans
      t={t}
      i18nKey="cases.reports.by"
      components={{
        player:
          reporterUuid == null || reporterName == null ? (
            <span>{t("actors.erased")}</span>
          ) : (
            <PlayerLink uuid={reporterUuid}>{reporterName}</PlayerLink>
          ),
      }}
    />
  );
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
          tone="warning"
          title={report.reason}
          detail={<ReportSource report={report} />}
          at={report.reportedAt}
        />
      ))}
    </EventsCard>
  );
}

/** What the team wrote about this case, also once it is closed. */
function Comments({ details, loading }: CaseViewProps) {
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

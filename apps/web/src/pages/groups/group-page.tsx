import type {
  GroupOverview,
  GroupSettings,
  GroupView,
} from "@ogcloud/api-client";
import {
  getGroupGetQueryKey,
  getGroupListQueryKey,
  useGroupGet,
  useGroupUpdate,
  useOverviewGet,
  useOverviewHistory,
  useRuntimeList,
  useServerList,
} from "@ogcloud/api-client/react";
import { GroupUpdateBody } from "@ogcloud/api-client/zod";
import { layout } from "@ogcloud/tokens";
import {
  Button,
  Card,
  isNearlyFull,
  KpiTile,
  Loading,
  MoreMenu,
  Note,
  PageHeader,
  type TableFailure,
  Tabs,
  TimeSeriesChart,
  Value,
} from "@ogcloud/ui";
import { useParams, useSearch } from "@tanstack/react-router";
import { Construction, Info, Layers, Play, Plus, SaveOff } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { z } from "zod";
import { ChangesCard } from "../../changes-card.tsx";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import { EditorForm, EditorPage, useRecordForm } from "../../editing.tsx";
import { loadFailure } from "../../errors.ts";
import { ActivityLink } from "../../event-item.tsx";
import { keepingMaintenance } from "../../form.tsx";
import { useFormat } from "../../format.ts";
import { useHourlyChange } from "../../history.ts";
import { JobNotes } from "../../jobs.tsx";
import { sectionIn } from "../../list-filters.ts";
import { LoadFailed } from "../../load-failed.tsx";
import { useCan } from "../../permissions.ts";
import {
  placeholderGroup,
  placeholderGroupOverview,
  placeholderHistory,
} from "../../placeholders.ts";
import { isFirstTry } from "../../queries.ts";
import { TileLink } from "../../tile-link.tsx";
import { DAY_MS, HISTORY_REFRESH_MS, LIVE_REFRESH_MS } from "../../timing.ts";
import { type GroupState, useGroupActions } from "./group-actions.tsx";
import { waitsForNewServers, withGroupRules } from "./group-rules.ts";
import { GroupSettingsFields } from "./group-settings-fields.tsx";
import { DefaultGroupBadge, GroupStatusBadge } from "./group-status.tsx";
import { useMaintenanceEffect } from "./maintenance-effect.ts";
import { StartNote } from "./start-notes.tsx";
import { TemplatesPanel } from "./templates-panel.tsx";

// The header owns maintenance: the form shows no field for it, and a save keeps the value the edits began from.
const SettingsForm = z.object({ settings: GroupUpdateBody.shape.settings });

/** The group page's search: a link can open it on its templates, as creating a group from a modpack does. */
export const groupSearch = (search: Record<string, unknown>) =>
  sectionIn(["templates"], search);

/** One group's page: its settings edited in place with a save bar, its live load beside them (D-0210). */
export function GroupPage() {
  const { t } = useTranslation("web");
  const { groupId } = useParams({ from: "/app/groups/$groupId" });
  const group = useGroupGet(groupId);
  // Live load comes from the overview, which a role may lack beside groups:read.
  const canSeeLoad = useCan("overview:read");
  const overview = useOverviewGet({
    query: { refetchInterval: LIVE_REFRESH_MS, enabled: canSeeLoad },
  });

  return (
    <DetailPage
      area="groups"
      icon={Layers}
      query={group}
      subject={group.data?.data}
      placeholder={placeholderGroup}
      idOf={({ id }) => id}
      waits={isFirstTry(overview)}
    >
      {(view, loading) => (
        <GroupEditor
          view={view}
          loading={loading}
          live={overview.data?.data.groups.find(({ id }) => id === view.id)}
          liveFailure={loadFailure(overview, t)}
        />
      )}
    </DetailPage>
  );
}

interface GroupEditorProps {
  view: GroupView;
  loading: boolean;
  /** What runs of it; nothing for a role that may not see that, or while it is unknown. */
  live: GroupOverview | undefined;
  liveFailure: TableFailure | undefined;
}

function GroupEditor({ view, loading, live, liveFailure }: GroupEditorProps) {
  const { t } = useTranslation("web");
  const canWrite = useCan("groups:write");
  const canRequest = useCan("servers:command");
  const canReadRuntimes = useCan("network:read");
  const runtime = useRuntimeList({ query: { enabled: canReadRuntimes } });
  const profiles = runtime.data?.data ?? [];
  const canSeeLoad = useCan("overview:read");
  const canReadTemplates = useCan("templates:read");
  const actions = useGroupActions({
    onDeleted: useLeaveDeleted("/groups"),
  });
  const effectOf = useMaintenanceEffect();
  const { section } = useSearch({ from: "/app/groups/$groupId" });
  // Only opens on the tab: writing it back would count as leaving, which unsaved settings question.
  const [tab, setTab] = useState<"settings" | "templates">(
    canReadTemplates ? (section ?? "settings") : "settings",
  );
  const update = useGroupUpdate();
  const { maintenance } = view.settings;
  const state: GroupState = {
    id: view.id,
    type: view.type,
    maintenance,
    crashLoopPaused: live?.crashLoopPaused ?? false,
  };
  // A server saves its files until it is gone, which only the list shows; whoever cannot read it is warned either way.
  const canReadServers = useCan("servers:read");
  const servers = useServerList(
    { groupId: view.id },
    {
      query: {
        refetchInterval: LIVE_REFRESH_MS,
        enabled: canReadServers && view.type === "STATIC",
      },
    },
  );
  const overruledBy =
    view.type !== "STATIC"
      ? undefined
      : servers.data?.data.length !== 0
        ? "save"
        : live?.saveFailed === true
          ? "volume"
          : undefined;
  const restart = () => void actions.request("restart", state);
  const { form, changes, saving } = useRecordForm({
    view,
    schema: withGroupRules<{ settings: GroupSettings }>(
      SettingsForm,
      t,
      profiles,
    ),
    save: (body, base) =>
      update.mutateAsync({
        id: base.id,
        data: keepingMaintenance(body, base),
      }),
    queryKey: getGroupGetQueryKey(view.id),
    listPath: getGroupListQueryKey()[0],
    said: (saved, base) =>
      live?.running === 0 || !waitsForNewServers(base.settings, saved.settings)
        ? undefined
        : {
            message: t("groups.detail.savedForLater"),
            // Stays a little longer than a mere confirmation.
            tone: "info",
            // Its dialog is the page's.
            ofPage: true,
            action: {
              label: t("groups.actions.restart"),
              onPress: restart,
            },
          },
  });

  return (
    <EditorPage>
      <PageHeader
        title={<Value>{view.id}</Value>}
        badges={
          <>
            {live === undefined ? null : <GroupStatusBadge group={live} />}
            <DefaultGroupBadge id={view.id} />
          </>
        }
        actions={
          <>
            {/* What a list shows in a row stands beside it, or in the notes below. */}
            <MoreMenu
              groups={actions
                .actionsFor(state)
                .map((group) => group.filter(({ inline }) => inline !== true))}
            />
            {canWrite && !maintenance ? (
              <Button
                icon={Construction}
                data-skeleton=""
                onClick={() => actions.request("startMaintenance", state)}
              >
                {t("groups.actions.startMaintenance")}
              </Button>
            ) : null}
            {canRequest ? (
              <Button
                icon={Plus}
                onClick={() => actions.request("requestServer", state)}
              >
                {t("groups.actions.requestServer")}
              </Button>
            ) : null}
          </>
        }
      />
      {maintenance ? (
        // The header's badge names the state; the note says what it means and carries the way out.
        <Note
          tone="warning"
          icon={Construction}
          action={
            canWrite ? (
              <Button
                size="sm"
                icon={Play}
                onClick={() => actions.request("endMaintenance", state)}
              >
                {t("groups.actions.endMaintenance")}
              </Button>
            ) : undefined
          }
        >
          {t(`groups.detail.maintenance.${effectOf(view)}`)}
        </Note>
      ) : null}
      {live === undefined ? null : (
        <StartNote
          group={live}
          onResume={() => actions.request("resume", state)}
        />
      )}
      {live?.saveFailed === true ? (
        <Note tone="warning" icon={SaveOff}>
          {t("groups.detail.saveFailed")}
        </Note>
      ) : null}
      <JobNotes kinds={["group.restart"]} groupId={view.id} />
      <Tabs
        label={t("groups.detail.sections")}
        value={tab}
        onValueChange={setTab}
        tabs={[
          {
            value: "settings",
            label: t("groups.detail.settings"),
            changed: changes > 0,
            keepMounted: true,
            content: (
              <EditorForm
                form={form}
                canWrite={canWrite}
                changes={changes}
                saving={saving}
                aside={
                  <>
                    {canSeeLoad ? (
                      <LivePanel
                        groupId={view.id}
                        live={live}
                        failure={liveFailure}
                      />
                    ) : (
                      <Note tone="info" icon={Info}>
                        {t("groups.detail.liveHidden")}
                      </Note>
                    )}
                    <ChangesCard
                      about={{ targetType: "groups", targetId: view.id }}
                      enabled={!loading}
                    />
                  </>
                }
              >
                {canWrite ? (
                  <p className="text-small text-text-2">
                    {t("groups.detail.whenItCounts")}
                  </p>
                ) : null}
                <GroupSettingsFields
                  form={form}
                  fields="settings"
                  type={view.type}
                  profiles={profiles}
                  runs={{ id: view.settings.profileId, name: view.runtime }}
                />
              </EditorForm>
            ),
          },
          ...(canReadTemplates
            ? [
                {
                  value: "templates" as const,
                  label: t("groups.detail.templates"),
                  // An upload or import on its way keeps its progress while the settings show.
                  keepMounted: true,
                  content: (
                    <TemplatesPanel
                      groupId={view.id}
                      open={tab === "templates"}
                      type={view.type}
                      profile={profiles.find(
                        (profile) => profile.id === view.settings.profileId,
                      )}
                      overruledBy={overruledBy}
                      restart={
                        canWrite &&
                        view.type !== "STATIC" &&
                        (live?.running ?? 0) > 0
                          ? restart
                          : undefined
                      }
                    />
                  ),
                },
              ]
            : []),
        ]}
      />
      {actions.dialogs}
    </EditorPage>
  );
}

/** What the group runs right now against an hour ago, and its players over the last day (D-0231). */
function LivePanel({
  groupId,
  live,
  failure: liveFailure,
}: {
  groupId: string;
  live: GroupOverview | undefined;
  /** Why the live numbers did not come, if they did not. */
  failure: TableFailure | undefined;
}) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const history = useOverviewHistory(
    { groupId },
    { query: { refetchInterval: HISTORY_REFRESH_MS } },
  );
  const now = Date.now();
  const samples = (history.data?.data ?? placeholderHistory(now)).points;
  const points = samples.map((point) => ({
    at: new Date(point.at),
    value: point.players,
  }));
  // Only real samples make a baseline; the placeholders exist to draw the chart's skeleton.
  const change = useHourlyChange(history.data?.data.points ?? []);
  const failure = loadFailure(history, t);
  const load = live ?? placeholderGroupOverview;

  return (
    <>
      {live === undefined && liveFailure !== undefined ? (
        <LoadFailed failure={liveFailure} />
      ) : (
        <Loading when={live === undefined}>
          <div className="grid grid-cols-2 gap-6">
            <TileLink to="/servers" search={{ group: groupId }}>
              <KpiTile
                label={t("fields.servers")}
                value={load.running}
                format={format.number}
                caption={
                  load.pending > 0
                    ? t("groups.starting", { count: load.pending })
                    : undefined
                }
                delta={change(load.running, (point) => point.running)}
              />
            </TileLink>
            <KpiTile
              label={t("fields.players")}
              value={load.players}
              format={format.number}
              caption={t("groups.limit", { max: format.number(load.capacity) })}
              delta={change(load.players, (point) => point.players)}
              warn={isNearlyFull(load.players, load.capacity)}
            />
          </div>
        </Loading>
      )}
      <Card
        title={t("groups.detail.chartTitle")}
        actions={
          <ActivityLink section="scaling" narrowed={{ group: groupId }} />
        }
      >
        {failure !== undefined && history.data === undefined ? (
          <LoadFailed failure={failure} />
        ) : points.length < 2 ? (
          <p className="text-small text-text-3">
            {t("overview.players.empty")}
          </p>
        ) : (
          <Loading when={history.data === undefined}>
            <TimeSeriesChart
              label={t("groups.detail.chart", { id: groupId })}
              series={[{ name: t("fields.players"), points }]}
              period={[new Date(now - DAY_MS), new Date(now)]}
              height={layout.chartHeights.compact}
              formatValue={format.number}
              formatTime={format.clock}
            />
          </Loading>
        )}
      </Card>
    </>
  );
}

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
} from "@ogcloud/api-client/react";
import { GroupUpdateBody } from "@ogcloud/api-client/zod";
import { layout } from "@ogcloud/tokens";
import {
  Button,
  Card,
  type KpiDelta,
  KpiTile,
  Loading,
  Note,
  PageHeader,
  type TableFailure,
  Tabs,
  TimeSeriesChart,
  Value,
} from "@ogcloud/ui";
import { Link, useParams, useSearch } from "@tanstack/react-router";
import {
  Construction,
  Info,
  Layers,
  OctagonPause,
  Play,
  Plus,
  RotateCw,
  Trash2,
  TriangleAlert,
} from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { z } from "zod";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailFallback, isUnavailable } from "../../detail-fallback.tsx";
import { EditorForm, EditorPage, useDetailSave } from "../../editing.tsx";
import { loadFailure } from "../../errors.ts";
import { keepingMaintenance, useViewSettingsForm } from "../../form.tsx";
import { useFormat } from "../../format.ts";
import { sampleHourAgo } from "../../history.ts";
import { LoadFailed } from "../../load-failed.tsx";
import { MoreMenu } from "../../more-menu.tsx";
import { useCan } from "../../permissions.ts";
import {
  placeholderGroup,
  placeholderGroupOverview,
  placeholderHistory,
} from "../../placeholders.ts";
import { RequestServerDialog } from "../servers/request-server-dialog.tsx";
import { useGroupActions } from "./group-actions.tsx";
import { withGroupRules } from "./group-rules.ts";
import { GroupSettingsFields } from "./group-settings-fields.tsx";
import { GroupStatusBadge } from "./group-status.tsx";
import { useMaintenanceEffect } from "./maintenance-effect.ts";
import { TemplatesPanel } from "./templates-panel.tsx";

const LIVE_REFRESH_MS = 10_000;
const HISTORY_REFRESH_MS = 60_000;
const DAY_MS = 86_400_000;
// A group this full warns, like its capacity meters.
const FULL_AT = 0.9;
// The header owns maintenance: the form shows no field for it, and a save keeps the value the edits began from.
const SettingsForm = z.object({ settings: GroupUpdateBody.shape.settings });

/** The group page's search: a link can open it on its templates, as creating a group from a modpack does. */
export function groupSearch(search: Record<string, unknown>): {
  section?: "templates";
} {
  return search.section === "templates" ? { section: "templates" } : {};
}

/** One group's page: its settings edited in place with a save bar, its live load beside them (D-0210). */
export function GroupPage() {
  const { t } = useTranslation("web");
  const { groupId } = useParams({ from: "/app/groups/$groupId" });
  const group = useGroupGet(groupId);

  if (isUnavailable(group)) {
    return (
      <DetailFallback
        query={group}
        icon={Layers}
        goneTitle={t("groups.detail.gone")}
        goneDescription={t("groups.detail.goneDescription")}
        failedTitle={t("groups.detail.failed")}
        back={
          <Link to="/groups" className="font-label text-accent">
            {t("groups.detail.back")}
          </Link>
        }
      />
    );
  }
  const view = group.data?.data;
  // A new key when the data arrives, so the form starts from it rather than from the placeholder.
  return (
    <Loading when={view === undefined}>
      <GroupEditor
        key={view === undefined ? "loading" : `loaded:${view.id}`}
        view={view ?? placeholderGroup}
      />
    </Loading>
  );
}

function GroupEditor({ view }: { view: GroupView }) {
  const { t } = useTranslation("web");
  const canWrite = useCan("groups:write");
  const canRequest = useCan("servers:command");
  const canReadRuntimes = useCan("network:read");
  const runtime = useRuntimeList({ query: { enabled: canReadRuntimes } });
  const profiles = runtime.data?.data ?? [];
  // Live load comes from the overview, which a role may lack beside groups:read.
  const canSeeLoad = useCan("overview:read");
  const canReadTemplates = useCan("templates:read");
  const overview = useOverviewGet({
    query: { refetchInterval: LIVE_REFRESH_MS, enabled: canSeeLoad },
  });
  const actions = useGroupActions({
    onDeleted: useLeaveDeleted("/groups"),
  });
  const effect = useMaintenanceEffect(
    view.settings.maintenance ? view : undefined,
  );
  const [requesting, setRequesting] = useState(false);
  const { section } = useSearch({ from: "/app/groups/$groupId" });
  // Only opens on the tab: writing it back would count as leaving, which unsaved settings question.
  const [tab, setTab] = useState<"settings" | "templates">(
    canReadTemplates ? (section ?? "settings") : "settings",
  );
  const update = useGroupUpdate();
  const live = overview.data?.data.groups.find((group) => group.id === view.id);
  const outcome = useDetailSave<GroupView>(
    getGroupGetQueryKey(view.id),
    getGroupListQueryKey()[0],
  );

  const { form, changes, saving } = useViewSettingsForm({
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
    ...outcome,
  });

  const menu = canWrite
    ? [
        [
          {
            label: t("groups.actions.delete"),
            icon: Trash2,
            danger: true,
            onSelect: () => actions.request("delete", view),
          },
        ],
      ]
    : [];

  return (
    <EditorPage>
      <PageHeader
        title={<Value>{view.id}</Value>}
        badges={live === undefined ? null : <GroupStatusBadge group={live} />}
        actions={
          <>
            <MoreMenu groups={menu} />
            {canWrite && view.settings.maintenance ? (
              <Button
                icon={RotateCw}
                onClick={() => actions.request("restart", view)}
              >
                {t("groups.actions.restart")}
              </Button>
            ) : null}
            {canWrite && !view.settings.maintenance ? (
              <Button
                icon={Construction}
                data-skeleton=""
                onClick={() => actions.request("startMaintenance", view)}
              >
                {t("groups.actions.startMaintenance")}
              </Button>
            ) : null}
            {canRequest ? (
              <Button icon={Plus} onClick={() => setRequesting(true)}>
                {t("servers.request.submit")}
              </Button>
            ) : null}
          </>
        }
      />
      {view.settings.maintenance ? (
        // The header's badge names the state; the note says what it means and carries the way out.
        <Note
          tone="warning"
          icon={Construction}
          action={
            canWrite ? (
              <Button
                size="sm"
                icon={Play}
                onClick={() => actions.request("endMaintenance", view)}
              >
                {t("groups.actions.endMaintenance")}
              </Button>
            ) : undefined
          }
        >
          {t(`groups.detail.maintenance.${effect}`)}
        </Note>
      ) : null}
      {live?.crashLoopPaused === true ? (
        <Note
          tone="danger"
          icon={OctagonPause}
          action={
            canWrite ? (
              <Button
                size="sm"
                icon={Play}
                onClick={() => actions.request("resume", view)}
              >
                {t("groups.actions.resume")}
              </Button>
            ) : undefined
          }
        >
          {t("overview.paused.reason")}
        </Note>
      ) : null}
      {live?.saveFailed === true ? (
        <Note tone="warning" icon={TriangleAlert}>
          {t("groups.detail.saveFailed")}
        </Note>
      ) : null}
      <Tabs
        label={t("groups.detail.sections")}
        value={tab}
        onValueChange={setTab}
        tabs={[
          {
            value: "settings",
            label: t("groups.detail.settings"),
            keepMounted: true,
            content: (
              <EditorForm
                form={form}
                canWrite={canWrite}
                changes={changes}
                saving={saving}
                aside={
                  canSeeLoad ? (
                    <LivePanel
                      groupId={view.id}
                      live={live}
                      failure={loadFailure(overview, t)}
                    />
                  ) : (
                    <Note tone="info" icon={Info}>
                      {t("groups.detail.liveHidden")}
                    </Note>
                  )
                }
              >
                <GroupSettingsFields
                  form={form}
                  fields="settings"
                  type={view.type}
                  profiles={profiles}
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
                      // While the live load is unknown the warning shows, since a running server cannot be ruled out.
                      staticRunning={
                        live === undefined || live.running + live.pending > 0
                      }
                    />
                  ),
                },
              ]
            : []),
        ]}
      />
      {actions.dialogs}
      <RequestServerDialog
        open={requesting}
        onOpenChange={setRequesting}
        groupIds={[view.id]}
      />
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
  const hourAgo = sampleHourAgo(history.data?.data.points ?? [], now);
  const failure = loadFailure(history, t);
  const load = live ?? placeholderGroupOverview;
  const delta = (change: number | undefined): KpiDelta | undefined =>
    change === undefined
      ? undefined
      : {
          change: format.signed(change),
          basis: t("overview.kpi.basis"),
          trend: change > 0 ? "up" : change < 0 ? "down" : "flat",
        };

  return (
    <>
      {live === undefined && liveFailure !== undefined ? (
        <LoadFailed failure={liveFailure} />
      ) : (
        <Loading when={live === undefined}>
          <div className="grid grid-cols-2 gap-6">
            <KpiTile
              label={t("groups.columns.servers")}
              value={load.running}
              format={format.number}
              caption={
                load.pending > 0
                  ? t("groups.starting", { count: load.pending })
                  : undefined
              }
              delta={delta(
                hourAgo === undefined
                  ? undefined
                  : load.running - hourAgo.running,
              )}
            />
            <KpiTile
              label={t("groups.columns.players")}
              value={load.players}
              format={format.number}
              caption={t("groups.limit", { max: format.number(load.capacity) })}
              delta={delta(
                hourAgo === undefined
                  ? undefined
                  : load.players - hourAgo.players,
              )}
              warn={
                load.capacity > 0 && load.players / load.capacity >= FULL_AT
              }
            />
          </div>
        </Loading>
      )}
      <Card title={t("groups.detail.chartTitle")}>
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
              series={[{ name: t("overview.players.series"), points }]}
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

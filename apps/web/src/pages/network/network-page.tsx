import {
  type NetworkSettingsFields,
  NetworkSettingsFieldsDateFormat,
  type NetworkSettingsView,
} from "@ogcloud/api-client";
import {
  getModerationSettingGetQueryKey,
  getNetworkGetQueryKey,
  useNetworkAcceptEula,
  useNetworkGet,
  useNetworkRestart,
  useNetworkRotateForwardingToken,
  useNetworkUpdate,
  useOverviewGet,
} from "@ogcloud/api-client/react";
import { NetworkUpdateBody } from "@ogcloud/api-client/zod";
import {
  Button,
  Card,
  ConfirmDialog,
  Loading,
  Note,
  PageHeader,
  useToast,
} from "@ogcloud/ui";
import { useStore } from "@tanstack/react-form";
import {
  Construction,
  FileWarning,
  KeyRound,
  Play,
  RotateCw,
} from "lucide-react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import {
  EditorForm,
  EditorPage,
  useDetailSave,
  useRecordForm,
} from "../../editing.tsx";
import {
  loadFailure,
  useConfirmFailure,
  useFailureToast,
} from "../../errors.ts";
import { keepingMaintenance, settingsSchema } from "../../form.tsx";
import { MINECRAFT_EULA_URL } from "../../links.ts";
import { LoadFailed } from "../../load-failed.tsx";
import { LookCard } from "../../look-card.tsx";
import { MoreMenu } from "../../more-menu.tsx";
import { usePendingAction } from "../../pending-action.ts";
import { useCan, useIsOwner } from "../../permissions.ts";
import { placeholderNetwork } from "../../placeholders.ts";
import { RollDialog } from "../../roll-dialog.tsx";
import { useTextValidator } from "../../texts.ts";
import { useBackendGroupIds } from "../groups/group-ids.ts";
import { MaintenanceBadge } from "./maintenance-badge.tsx";
import { useNetworkMaintenance } from "./network-actions.ts";
import { type LookFocus, NetworkLook } from "./network-look.tsx";
import { ROUTING_STRATEGIES } from "./routing.ts";
import { RuntimeCard } from "./runtime-card.tsx";
import { useSectionInView } from "./section-in-view.ts";
import { ServerIconField } from "./server-icon-field.tsx";

// The header owns maintenance: the form shows no field for it, and a save keeps the value the edits began from.
const SettingsForm = settingsSchema<NetworkSettingsFields>(NetworkUpdateBody);

/** The network's settings: what players see before and while joining, where they land, and its runtimes. */
export function NetworkPage() {
  const { t } = useTranslation("web");
  const network = useNetworkGet();
  const failure = loadFailure(network, t);
  if (network.data === undefined && failure !== undefined) {
    return (
      <EditorPage>
        <PageHeader title={t("nav.network")} />
        <LoadFailed failure={failure} />
      </EditorPage>
    );
  }
  const view = network.data?.data;
  // A new key when the data arrives, so the form starts from it rather than from the placeholder.
  return (
    <Loading when={view === undefined}>
      <NetworkEditor
        key={view === undefined ? "loading" : "loaded"}
        view={view ?? placeholderNetwork}
      />
    </Loading>
  );
}

type NetworkAction = "restart" | "rotate" | "maintenance";

function NetworkEditor({ view }: { view: NetworkSettingsView }) {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  const keepOpen = useConfirmFailure();
  const canWrite = useCan("network:write");
  const callerIsOwner = useIsOwner();
  const canReadOverview = useCan("overview:read");
  const overview = useOverviewGet({ query: { enabled: canReadOverview } });
  const update = useNetworkUpdate();
  const maintenance = useNetworkMaintenance();
  const restart = useNetworkRestart();
  const rotate = useNetworkRotateForwardingToken();
  const eula = useNetworkAcceptEula();
  const pending = usePendingAction<NetworkAction, true>();
  const section = useSectionInView(SECTION_IDS);
  const validators = {
    motd: useTextValidator("MOTD"),
    maintenanceMotd: useTextValidator("MAINTENANCE_MOTD"),
    maintenanceVersionName: useTextValidator("MAINTENANCE_VERSION_NAME"),
    maintenanceKickMessage: useTextValidator("MAINTENANCE_KICK_MESSAGE"),
    tablistHeader: useTextValidator("TABLIST_HEADER"),
    tablistFooter: useTextValidator("TABLIST_FOOTER"),
  };
  const groupIds = useBackendGroupIds();

  const shown = {
    queryKey: getNetworkGetQueryKey(),
    listPath: getModerationSettingGetQueryKey()[0],
  };
  const { onSaved } = useDetailSave<NetworkSettingsView>(
    shown.queryKey,
    shown.listPath,
  );
  const { form, changes, saving } = useRecordForm({
    view,
    schema: SettingsForm,
    save: (body, base) =>
      update.mutateAsync({ data: keepingMaintenance(body, base) }),
    ...shown,
  });
  const settings = useStore(form.store, (state) => state.values.settings);
  const started = (message: string) => () => toast({ message });

  return (
    <EditorPage>
      <PageHeader
        title={t("nav.network")}
        badges={<MaintenanceBadge maintenance={view.settings.maintenance} />}
        actions={
          canWrite ? (
            <>
              <MoreMenu
                groups={[
                  [
                    ...(view.settings.maintenance
                      ? [
                          {
                            label: t("network.restart.action"),
                            icon: RotateCw,
                            onSelect: () => pending.open("restart", true),
                          },
                        ]
                      : []),
                    {
                      label: t("network.rotate.action"),
                      icon: KeyRound,
                      onSelect: () => pending.open("rotate", true),
                    },
                  ],
                ]}
              />
              {view.settings.maintenance ? (
                <Button
                  icon={Play}
                  data-skeleton=""
                  loading={maintenance.isPending}
                  onClick={() =>
                    maintenance.mutate(false, {
                      onSuccess: started(t("overview.maintenanceEnded")),
                      onError: failed,
                    })
                  }
                >
                  {t("overview.endMaintenance")}
                </Button>
              ) : (
                <Button
                  icon={Construction}
                  data-skeleton=""
                  onClick={() => pending.open("maintenance", true)}
                >
                  {t("overview.startMaintenance")}
                </Button>
              )}
            </>
          ) : undefined
        }
      />
      {view.eulaAcceptedAt == null ? (
        <Note
          tone="warning"
          icon={FileWarning}
          action={
            callerIsOwner ? (
              <Button
                size="sm"
                loading={eula.isPending}
                onClick={() =>
                  eula.mutate(undefined, {
                    onSuccess: onSaved,
                    onError: failed,
                  })
                }
              >
                {t("network.eula.accept")}
              </Button>
            ) : undefined
          }
        >
          <span className="font-label">{t("overview.eula")}</span>{" "}
          {t("network.eula.description")}{" "}
          <a
            href={MINECRAFT_EULA_URL}
            target="_blank"
            rel="noreferrer"
            className="text-accent underline-offset-2 hover:underline"
          >
            {t("network.eula.read")}
          </a>
        </Note>
      ) : null}
      <EditorForm
        form={form}
        canWrite={canWrite}
        changes={changes}
        saving={saving}
        aside={
          <>
            <LookCard>
              <NetworkLook
                settings={settings}
                online={overview.data?.data.playersOnline}
                focus={FOCUS[section ?? ""] ?? null}
              />
            </LookCard>
            {view.eulaAcceptedAt == null ? null : (
              <Card title={t("network.eula.title")}>
                <div className="flex flex-col gap-2">
                  <span>
                    {t("network.eula.acceptedAt")}{" "}
                    <Ago at={view.eulaAcceptedAt} className="" />
                  </span>
                  <a
                    href={MINECRAFT_EULA_URL}
                    target="_blank"
                    rel="noreferrer"
                    className="inline-flex min-h-6 items-center self-start font-label text-accent text-small underline-offset-2 hover:underline"
                  >
                    {t("network.eula.read")}
                  </a>
                </div>
              </Card>
            )}
          </>
        }
      >
        <Card id="network-server-list" title={t("network.form.serverList")}>
          <div className="flex flex-col gap-3">
            <form.AppField name="settings.serverIcon">
              {(field) => (
                <ServerIconField
                  value={field.state.value ?? null}
                  onValueChange={field.handleChange}
                />
              )}
            </form.AppField>
            <form.AppField name="settings.motd" validators={validators.motd}>
              {(field) => (
                <field.TagTextFormField
                  multiline
                  field="MOTD"
                  label={t("network.form.motd")}
                  hint={t("network.form.motdHint")}
                />
              )}
            </form.AppField>
            <form.AppField name="settings.maxPlayers">
              {(field) => (
                <field.NumberField
                  label={t("network.form.maxPlayers")}
                  hint={t("network.form.maxPlayersHint")}
                />
              )}
            </form.AppField>
          </div>
        </Card>
        <Card id="network-maintenance" title={t("network.form.maintenance")}>
          <div className="flex flex-col gap-3">
            <form.AppField
              name="settings.maintenanceMotd"
              validators={validators.maintenanceMotd}
            >
              {(field) => (
                <field.TagTextFormField
                  multiline
                  field="MAINTENANCE_MOTD"
                  label={t("network.form.motd")}
                />
              )}
            </form.AppField>
            <form.AppField
              name="settings.maintenanceVersionName"
              validators={validators.maintenanceVersionName}
            >
              {(field) => (
                <field.TagTextFormField
                  field="MAINTENANCE_VERSION_NAME"
                  label={t("network.form.versionName")}
                  hint={t("network.form.maintenanceVersionHint")}
                />
              )}
            </form.AppField>
            <form.AppField
              name="settings.maintenanceKickMessage"
              validators={validators.maintenanceKickMessage}
            >
              {(field) => (
                <field.TagTextFormField
                  field="MAINTENANCE_KICK_MESSAGE"
                  label={t("network.form.kickMessage")}
                  hint={t("network.form.kickMessageHint")}
                />
              )}
            </form.AppField>
          </div>
        </Card>
        <Card id="network-tablist" title={t("network.form.tablist")}>
          <div className="flex flex-col gap-3">
            <form.AppField name="settings.tablistEnabled">
              {(field) => (
                <field.SwitchField
                  label={t("network.form.tablistEnabled")}
                  description={t("network.form.tablistEnabledHint")}
                />
              )}
            </form.AppField>
            <form.AppField
              name="settings.tablistHeader"
              validators={validators.tablistHeader}
            >
              {(field) => (
                <field.TagTextFormField
                  multiline
                  field="TABLIST_HEADER"
                  label={t("network.form.header")}
                />
              )}
            </form.AppField>
            <form.AppField
              name="settings.tablistFooter"
              validators={validators.tablistFooter}
            >
              {(field) => (
                <field.TagTextFormField
                  multiline
                  field="TABLIST_FOOTER"
                  label={t("network.form.footer")}
                />
              )}
            </form.AppField>
          </div>
        </Card>
        <Card id="network-players" title={t("network.form.players")}>
          <div className="flex flex-col gap-3">
            <div className="grid grid-cols-2 gap-4">
              <form.AppField name="settings.defaultGroupId">
                {(field) => (
                  <field.SelectField
                    label={t("network.form.defaultGroup")}
                    hint={t("network.form.defaultGroupHint")}
                    options={groupIds.map((id) => ({ value: id, label: id }))}
                  />
                )}
              </form.AppField>
              <form.AppField name="settings.routingStrategy">
                {(field) => (
                  <field.SelectField
                    label={t("network.form.routing")}
                    hint={t(`network.routing.${field.state.value}`)}
                    options={ROUTING_STRATEGIES.map((strategy) => ({
                      value: strategy,
                      label: t(`network.routing.names.${strategy}`),
                    }))}
                  />
                )}
              </form.AppField>
            </div>
            <form.AppField name="settings.permissionSystemEnabled">
              {(field) => (
                <field.SwitchField
                  label={t("network.form.permissions")}
                  description={t("network.form.permissionsHint")}
                />
              )}
            </form.AppField>
          </div>
        </Card>
        <Card id="network-dates" title={t("network.form.dates")}>
          <div className="grid grid-cols-2 gap-4">
            <form.AppField name="settings.timeZone">
              {(field) => (
                <field.ComboboxField
                  label={t("network.form.timeZone")}
                  hint={t("network.form.timeZoneHint")}
                  placeholder={t("network.form.timeZonePick")}
                  options={TIME_ZONES}
                />
              )}
            </form.AppField>
            <form.AppField name="settings.dateFormat">
              {(field) => (
                <field.SelectField
                  label={t("network.form.dateFormat")}
                  options={DATE_FORMATS.map((format) => ({
                    value: format,
                    label: t(`network.dateFormats.${format}`),
                  }))}
                />
              )}
            </form.AppField>
          </div>
        </Card>
        <RuntimeCard anchor="network-runtimes" />
      </EditorForm>
      <ConfirmDialog
        open={pending.isOpen("maintenance")}
        onOpenChange={pending.onOpenChange}
        title={t("overview.maintenanceTitle")}
        description={t("overview.maintenanceDescription")}
        confirmLabel={t("overview.startMaintenance")}
        onConfirm={() =>
          maintenance
            .mutateAsync(true)
            .then(started(t("overview.maintenanceStarted")), keepOpen)
        }
      />
      <RollDialog
        open={pending.isOpen("restart")}
        onOpenChange={pending.onOpenChange}
        title={t("network.restart.title")}
        description={t("network.restart.description")}
        confirmLabel={t("network.restart.action")}
        typedName={t("network.typed")}
        onConfirm={(batchSize) =>
          restart
            .mutateAsync({ data: { batchSize } })
            .then(started(t("network.restart.started")), keepOpen)
        }
      />
      <ConfirmDialog
        open={pending.isOpen("rotate")}
        onOpenChange={pending.onOpenChange}
        title={t("network.rotate.title")}
        description={t("network.rotate.description")}
        confirmLabel={t("network.rotate.action")}
        typedName={t("network.typed")}
        onConfirm={() =>
          rotate
            .mutateAsync()
            .then(started(t("network.rotate.started")), keepOpen)
        }
      />
    </EditorPage>
  );
}

const DATE_FORMATS = Object.values(NetworkSettingsFieldsDateFormat);
// The browser's list leaves out UTC, which a new network has.
const TIME_ZONES = [
  ...new Set(["UTC", ...Intl.supportedValuesOf("timeZone")]),
].map((zone) => ({ value: zone, label: zone.replaceAll("_", " ") }));

// The form's sections in page order; the one being read picks what the preview shows.
const SECTION_IDS = [
  "network-server-list",
  "network-maintenance",
  "network-tablist",
  "network-players",
  "network-dates",
  "network-runtimes",
];
// The sections whose texts the preview shows.
const FOCUS: Partial<Record<string, LookFocus>> = {
  "network-server-list": "serverList",
  "network-maintenance": "maintenance",
  "network-tablist": "tablist",
};

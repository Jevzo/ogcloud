import type { CreateGroupRequest, GroupViewType } from "@ogcloud/api-client";
import {
  getGroupListQueryKey,
  getOverviewGetQueryKey,
  useGroupCreate,
  useRuntimeList,
} from "@ogcloud/api-client/react";
import { GroupCreateBody } from "@ogcloud/api-client/zod";
import { Card, Note, Switch, useToast } from "@ogcloud/ui";
import { useStore } from "@tanstack/react-form";
import { useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { TriangleAlert } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { CreatePage } from "../../editing.tsx";
import { loadFailure, useFailureToast } from "../../errors.ts";
import { countChanges, useAppForm } from "../../form.tsx";
import { useFormat } from "../../format.ts";
import { LoadFailed } from "../../load-failed.tsx";
import { useCan } from "../../permissions.ts";
import { invalidatePaths } from "../../queries.ts";
import { UploadGuard, useUploads } from "../../upload.tsx";
import { CapacitySummary } from "./capacity-summary.tsx";
import { newGroupSettings, settingsForType } from "./group-defaults.ts";
import { withGroupRules } from "./group-rules.ts";
import { GroupSettingsFields } from "./group-settings-fields.tsx";
import { NewGroupPack } from "./new-group-pack.tsx";
import {
  type PackChoice,
  packName,
  takesPacks,
  usePackImport,
} from "./pack-import.ts";

const TYPES: readonly GroupViewType[] = ["DYNAMIC", "STATIC", "PROXY"];

/** A new group: its name and type, then every setting, starting from the type's defaults (D-0210). */
export function GroupCreatePage() {
  const { t } = useTranslation("web");
  const format = useFormat();
  const toast = useToast();
  const failed = useFailureToast();
  const navigate = useNavigate();
  const client = useQueryClient();
  const canReadRuntimes = useCan("network:read");
  const runtime = useRuntimeList({ query: { enabled: canReadRuntimes } });
  const profiles = runtime.data?.data ?? [];
  const runtimeFailure =
    runtime.data === undefined ? loadFailure(runtime, t) : undefined;
  const create = useGroupCreate({
    mutation: {
      onSettled: () =>
        invalidatePaths(client, [
          getGroupListQueryKey()[0],
          getOverviewGetQueryKey()[0],
        ]),
    },
  });

  const canImport = useCan("templates:write");
  const uploads = useUploads();
  const importPack = usePackImport(uploads.send);
  // A pack fits the runtime it was picked for; another runtime drops it.
  const [picked, setPicked] = useState<{
    profileId: string;
    pack: PackChoice;
  }>();
  const created = useRef(false);
  const packFor = (profileId: string) =>
    picked?.profileId === profileId ? picked.pack : undefined;

  const form = useAppForm({
    defaultValues: {
      id: "",
      type: "DYNAMIC" as GroupViewType,
      settings: newGroupSettings("DYNAMIC", []),
    },
    validators: {
      onChange: withGroupRules<CreateGroupRequest>(
        GroupCreateBody,
        t,
        profiles,
      ),
    },
    onSubmit: async ({ value }) => {
      const pack = packFor(value.settings.profileId);
      // No server may start before the pack is in: a STATIC one would push its empty world over it (D-0123).
      const maintenance = value.settings.maintenance || pack !== undefined;
      try {
        await create.mutateAsync({
          data: { ...value, settings: { ...value.settings, maintenance } },
        });
      } catch (error) {
        failed(error);
        return;
      }
      created.current = true;
      toast({
        message: t(
          maintenance ? "groups.create.doneWaiting" : "groups.create.done",
          { id: value.id },
        ),
      });
      if (pack !== undefined) {
        // The group exists either way, and its templates offer the import again.
        const started = await importPack(value.id, pack).catch(
          (error: unknown) => {
            failed(error);
            return null;
          },
        );
        if (started === undefined) {
          toast({
            message: t("groups.create.pack.notSent", {
              pack: packName(pack),
              id: value.id,
            }),
            tone: "warning",
          });
          // Only leaving the page stops it here, and whoever left is where they wanted to be.
          return;
        }
      }
      void navigate({
        to: "/groups/$groupId",
        params: { groupId: value.id },
        search: maintenance ? { section: "templates" } : {},
      });
    },
  });
  const submitting = useStore(form.store, (state) => state.isSubmitting);
  const filled = () => {
    const { id, type, settings } = form.state.values;
    return (
      !created.current &&
      (id !== "" ||
        picked !== undefined ||
        countChanges(newGroupSettings(type, profiles), settings) > 0)
    );
  };

  // The runtime list arrives after the form; pick the type's profile once it does.
  useEffect(() => {
    if (form.getFieldValue("settings.profileId") !== "") return;
    const { profileId } = newGroupSettings(
      form.getFieldValue("type"),
      profiles,
    );
    if (profileId !== "") form.setFieldValue("settings.profileId", profileId);
  }, [form, profiles]);

  return (
    <CreatePage
      title={t("groups.create.title")}
      form={form}
      filled={filled}
      submitting={submitting}
      submitLabel={
        uploads.running === null
          ? t("groups.create.submit")
          : t("groups.create.pack.uploading", {
              percent: format.percent(uploads.running.share),
            })
      }
      onCancel={() => void navigate({ to: "/groups" })}
      aside={
        <form.Subscribe selector={(state) => state.values}>
          {({ type, settings }) => (
            <CapacitySummary type={type} settings={settings} />
          )}
        </form.Subscribe>
      }
    >
      <UploadGuard uploads={uploads} />
      {canReadRuntimes ? null : (
        <Note tone="warning" icon={TriangleAlert}>
          {t("groups.create.noRuntimes")}
        </Note>
      )}
      {runtimeFailure === undefined ? null : (
        <LoadFailed failure={runtimeFailure} />
      )}
      <Card title={t("groups.form.basics")}>
        <div className="flex flex-col gap-3">
          <form.AppField name="id">
            {(field) => (
              <field.TextField
                mono
                label={t("groups.form.id")}
                hint={t("groups.form.idHint")}
                placeholder="bedwars"
              />
            )}
          </form.AppField>
          <form.AppField name="type">
            {(field) => (
              <field.SegmentedField
                label={t("groups.form.type")}
                hint={t(`groups.form.typeHint.${field.state.value}`)}
                options={TYPES.map((type) => ({
                  value: type,
                  label: t(`groups.type.${type}`),
                }))}
                onChange={(type) => {
                  form.setFieldValue("settings", (settings) =>
                    settingsForType(
                      settings,
                      field.state.value,
                      type,
                      profiles,
                    ),
                  );
                  field.handleChange(type);
                }}
              />
            )}
          </form.AppField>
          <form.Subscribe
            selector={(state) => packFor(state.values.settings.profileId)}
          >
            {(pack) => (
              <form.Field name="settings.maintenance">
                {(field) => (
                  <Switch
                    label={t("groups.create.startNow")}
                    description={t(
                      pack === undefined
                        ? "groups.create.startNowHint"
                        : "groups.create.startNowPack",
                    )}
                    disabled={pack !== undefined}
                    checked={pack === undefined && !field.state.value}
                    onCheckedChange={(start) => field.handleChange(!start)}
                  />
                )}
              </form.Field>
            )}
          </form.Subscribe>
        </div>
      </Card>
      <form.Subscribe selector={(state) => state.values.type}>
        {(type) => (
          <GroupSettingsFields
            form={form}
            fields="settings"
            type={type}
            profiles={profiles}
            afterRuntime={
              <form.Subscribe
                selector={(state) => state.values.settings.profileId}
              >
                {(profileId) => {
                  const profile = profiles.find(({ id }) => id === profileId);
                  return canImport && takesPacks(profile) ? (
                    <NewGroupPack
                      key={profileId}
                      profile={profile}
                      pack={packFor(profileId)}
                      onPackChange={(pack) =>
                        setPicked(
                          pack === undefined ? undefined : { profileId, pack },
                        )
                      }
                    />
                  ) : null;
                }}
              </form.Subscribe>
            }
          />
        )}
      </form.Subscribe>
    </CreatePage>
  );
}

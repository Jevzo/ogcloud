import type { CreateGroupRequest, GroupViewType } from "@ogcloud/api-client";
import {
  getGroupListQueryKey,
  getOverviewGetQueryKey,
  useGroupCreate,
  useRuntimeList,
} from "@ogcloud/api-client/react";
import { GroupCreateBody } from "@ogcloud/api-client/zod";
import {
  Card,
  Field,
  Note,
  PageHeader,
  Segmented,
  useToast,
} from "@ogcloud/ui";
import { useStore } from "@tanstack/react-form";
import { useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { TriangleAlert } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import {
  CreateActions,
  EditorPage,
  editorAside,
  editorColumns,
} from "../../editing.tsx";
import { loadFailure, useFailureToast } from "../../errors.ts";
import { contractSchema, useAppForm } from "../../form.tsx";
import { LoadFailed } from "../../load-failed.tsx";
import { useCan } from "../../permissions.ts";
import { invalidatePaths } from "../../queries.ts";
import { CapacitySummary } from "./capacity-summary.tsx";
import { newGroupSettings } from "./group-defaults.ts";
import { GroupSettingsFields } from "./group-settings-fields.tsx";
import { NewGroupPack } from "./new-group-pack.tsx";
import { type PackChoice, takesPacks, usePackImport } from "./pack-import.ts";

const TYPES: readonly GroupViewType[] = ["DYNAMIC", "STATIC", "PROXY"];

/** A new group: its name and type, then every setting, starting from the type's defaults (D-0210). */
export function GroupCreatePage() {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  const navigate = useNavigate();
  const client = useQueryClient();
  const canReadRuntimes = useCan("network:read");
  const runtime = useRuntimeList({ query: { enabled: canReadRuntimes } });
  const profiles = runtime.data?.data ?? [];
  const runtimeFailure =
    runtime.data === undefined ? loadFailure(runtime) : undefined;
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
  const importPack = usePackImport();
  // A pack fits the runtime it was picked for; another runtime drops it.
  const [picked, setPicked] = useState<{
    profileId: string;
    pack: PackChoice;
  }>();
  const [sent, setSent] = useState<number>();
  // Leaving the page ends a pack's upload, which nothing would show any more.
  const leaving = useRef<AbortController>(null);
  useEffect(() => {
    const controller = new AbortController();
    leaving.current = controller;
    return () => controller.abort();
  }, []);
  const packFor = (profileId: string) =>
    picked?.profileId === profileId ? picked.pack : undefined;

  const form = useAppForm({
    defaultValues: {
      id: "",
      type: "DYNAMIC" as GroupViewType,
      settings: newGroupSettings("DYNAMIC", []),
    },
    validators: {
      onChange: contractSchema<CreateGroupRequest>(GroupCreateBody),
    },
    onSubmit: async ({ value }) => {
      const pack = packFor(value.settings.profileId);
      try {
        // No server may start before the pack is in: a STATIC one would push its empty world over it (D-0123).
        const settings =
          pack === undefined
            ? value.settings
            : { ...value.settings, maintenance: true };
        await create.mutateAsync({ data: { ...value, settings } });
      } catch (error) {
        failed(error);
        return;
      }
      toast({ message: t("groups.create.done", { id: value.id }) });
      if (pack !== undefined) {
        // The group exists either way; its templates offer the import again.
        const left = leaving.current?.signal;
        await importPack(value.id, pack, setSent, left).catch((error) => {
          if (left?.aborted !== true) failed(error);
        });
        if (left?.aborted === true) return;
        setSent(undefined);
      }
      void navigate({
        to: "/groups/$groupId",
        params: { groupId: value.id },
        search: pack === undefined ? {} : { section: "templates" },
      });
    },
  });
  const submitting = useStore(form.store, (state) => state.isSubmitting);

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
    <EditorPage>
      <PageHeader title={t("groups.create.title")} />
      <form
        className={editorColumns}
        onSubmit={(event) => {
          event.preventDefault();
          void form.handleSubmit();
        }}
      >
        <div className="flex min-w-0 flex-col gap-6">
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
              <form.Field name="type">
                {(field) => (
                  <Field
                    label={t("groups.form.type")}
                    hint={t(`groups.form.typeHint.${field.state.value}`)}
                  >
                    {() => (
                      <Segmented
                        label={t("groups.form.type")}
                        options={TYPES.map((type) => ({
                          value: type,
                          label: t(`groups.type.${type}`),
                        }))}
                        value={field.state.value}
                        onValueChange={(type) => {
                          field.handleChange(type);
                          form.setFieldValue(
                            "settings",
                            newGroupSettings(type, profiles),
                          );
                        }}
                      />
                    )}
                  </Field>
                )}
              </form.Field>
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
                      const profile = profiles.find(
                        ({ id }) => id === profileId,
                      );
                      return canImport && takesPacks(profile) ? (
                        <NewGroupPack
                          key={profileId}
                          profile={profile}
                          pack={packFor(profileId)}
                          onPackChange={(pack) =>
                            setPicked(
                              pack === undefined
                                ? undefined
                                : { profileId, pack },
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
          <CreateActions
            onCancel={() => void navigate({ to: "/groups" })}
            submitLabel={
              sent === undefined
                ? t("groups.create.submit")
                : t("templates.uploading", { percent: Math.floor(sent * 100) })
            }
            submitting={submitting}
          />
        </div>
        <div className={editorAside}>
          <form.Subscribe selector={(state) => state.values.settings}>
            {(settings) => <CapacitySummary settings={settings} />}
          </form.Subscribe>
        </div>
      </form>
    </EditorPage>
  );
}

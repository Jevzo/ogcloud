import type {
  GroupSettings,
  GroupViewType,
  ImageView,
  RuntimeProfileView,
} from "@ogcloud/api-client";
import { Card, Field, Input, Switch } from "@ogcloud/ui";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { SpacedListField } from "../../entry-list.tsx";
import { withFieldGroup } from "../../form.tsx";
import { memoryQuantity } from "../../quantity.ts";

const PERCENT = 100;

interface GroupSettingsFieldsProps {
  type: GroupViewType;
  profiles: readonly RuntimeProfileView[];
  /** The saved group's runtime, by its name also for a role that may not list them. */
  runs?: { id: string; name: string };
  /** What the chosen runtime calls for, below its card, such as a new group's modpack. */
  afterRuntime?: ReactNode;
}

/** Every editable setting of a group, in cards; the create page and a group's page share them (D-0210). */
export const GroupSettingsFields = withFieldGroup({
  defaultValues: {} as GroupSettings,
  props: { type: "DYNAMIC", profiles: [] } as GroupSettingsFieldsProps,
  render: function GroupSettingsFieldsRender({
    group,
    type,
    profiles,
    runs,
    afterRuntime,
  }) {
    const { t } = useTranslation("web");
    const role = type === "PROXY" ? "PROXY" : "BACKEND";
    const offered = profiles
      .filter((profile) => profile.role === role)
      .map((profile) => ({
        value: profile.id,
        label: profile.name,
        hint: t("groups.form.profileJava", { java: profile.javaVersion }),
      }));
    const listed =
      runs === undefined || offered.some(({ value }) => value === runs.id);
    // The catalog's minimum limit for the chosen profile (D-0177, D-0271); the API refuses less.
    const memoryLimitHint = (profile: RuntimeProfileView | undefined) => {
      const minimum = profile?.minimumMemoryBytes;
      return minimum == null
        ? t("groups.form.memoryLimitHint")
        : t("groups.form.memoryLimitHintMinimum", {
            profile: profile?.name,
            minimum: memoryQuantity(minimum),
          });
    };
    const seconds = t("groups.form.seconds");
    return (
      <div className="flex flex-col gap-6">
        <Card title={t("groups.form.runtime")}>
          <group.AppField
            name="profileId"
            validators={{
              // A new group has none until the runtimes are listed; the contract's schema takes any text.
              onChange: ({ value }) =>
                value === "" ? t("groups.form.pickProfile") : undefined,
            }}
          >
            {(field) => (
              <field.SelectField
                label={t("fields.runtime")}
                hint={t("groups.form.profileHint")}
                placeholder={t("groups.form.pickProfile")}
                options={
                  listed
                    ? offered
                    : [{ value: runs.id, label: runs.name }, ...offered]
                }
              />
            )}
          </group.AppField>
        </Card>
        {afterRuntime}
        {type === "STATIC" ? (
          // One server or none: nothing scales, so only whether it runs and how many it takes are left.
          <Card title={t("groups.form.staticSize")}>
            <div className="flex flex-col gap-3">
              <group.Field name="scaling.minOnline">
                {(field) => (
                  <Switch
                    label={t("groups.form.keepRunning")}
                    description={t("groups.form.keepRunningHint")}
                    checked={field.state.value > 0}
                    onCheckedChange={(on) => {
                      field.handleChange(on ? 1 : 0);
                      if (on) group.setFieldValue("scaling.maxInstances", 1);
                    }}
                  />
                )}
              </group.Field>
              <div className="grid grid-cols-2 gap-x-4">
                <group.AppField name="scaling.playersPerServer">
                  {(field) => (
                    <field.NumberField
                      label={t("groups.form.playersPerServer")}
                      hint={t("groups.form.playersPerServerStatic")}
                    />
                  )}
                </group.AppField>
              </div>
            </div>
          </Card>
        ) : (
          <Card title={t("groups.form.scaling")}>
            <div className="grid grid-cols-2 gap-x-4 gap-y-3">
              <group.AppField name="scaling.minOnline">
                {(field) => (
                  <field.NumberField
                    label={t("groups.form.minOnline")}
                    hint={t("groups.form.minOnlineHint")}
                  />
                )}
              </group.AppField>
              <group.AppField name="scaling.maxInstances">
                {(field) => (
                  <field.NumberField
                    label={t("groups.form.maxInstances")}
                    hint={t("groups.form.maxInstancesHint")}
                  />
                )}
              </group.AppField>
              <group.AppField name="scaling.playersPerServer">
                {(field) => (
                  <field.NumberField
                    label={t("groups.form.playersPerServer")}
                    hint={t("groups.form.playersPerServerHint")}
                  />
                )}
              </group.AppField>
              <group.AppField name="scaling.cooldownSeconds">
                {(field) => (
                  <field.NumberField
                    label={t("groups.form.cooldown")}
                    hint={t("groups.form.cooldownHint")}
                    suffix={seconds}
                  />
                )}
              </group.AppField>
              <group.AppField name="scaling.scaleUpThreshold">
                {(field) => (
                  <field.NumberField
                    label={t("groups.form.scaleUp")}
                    hint={t("groups.form.scaleUpHint")}
                    suffix="%"
                    scale={PERCENT}
                  />
                )}
              </group.AppField>
              <group.AppField name="scaling.scaleDownThreshold">
                {(field) => (
                  <field.NumberField
                    label={t("groups.form.scaleDown")}
                    hint={t("groups.form.scaleDownHint")}
                    suffix="%"
                    scale={PERCENT}
                  />
                )}
              </group.AppField>
            </div>
          </Card>
        )}
        <Card title={t("groups.form.resources")}>
          <div className="grid grid-cols-2 gap-x-4 gap-y-3">
            <group.AppField name="resources.memoryRequest">
              {(field) => (
                <field.TextField
                  mono
                  label={t("groups.form.memoryRequest")}
                  hint={t("groups.form.memoryHint")}
                />
              )}
            </group.AppField>
            <group.Subscribe selector={(state) => state.values.profileId}>
              {(profileId) => (
                <group.AppField name="resources.memoryLimit">
                  {(field) => (
                    <field.TextField
                      mono
                      label={t("groups.form.memoryLimit")}
                      hint={memoryLimitHint(
                        profiles.find((profile) => profile.id === profileId),
                      )}
                    />
                  )}
                </group.AppField>
              )}
            </group.Subscribe>
            <group.AppField name="resources.cpuRequest">
              {(field) => (
                <field.TextField
                  mono
                  label={t("groups.form.cpuRequest")}
                  hint={t("groups.form.cpuHint")}
                />
              )}
            </group.AppField>
            <group.AppField name="resources.cpuLimit">
              {(field) => (
                <field.TextField
                  optional
                  mono
                  label={t("groups.form.cpuLimit")}
                  hint={t("groups.form.cpuLimitHint")}
                />
              )}
            </group.AppField>
          </div>
        </Card>
        <Card title={t("groups.form.startup")}>
          <div className="flex flex-col gap-3">
            <group.AppField name="drainTimeoutSeconds">
              {(field) => (
                <field.NumberField
                  label={t("groups.form.drainTimeout")}
                  hint={
                    type === "PROXY"
                      ? t("groups.form.drainTimeoutProxy")
                      : t("groups.form.drainTimeoutHint")
                  }
                  suffix={seconds}
                />
              )}
            </group.AppField>
            <group.AppField name="jvmFlags">
              {() => (
                <SpacedListField
                  mono
                  title={t("groups.form.jvmFlags")}
                  label={t("groups.form.jvmFlag")}
                  hint={t("groups.form.jvmFlagsHint")}
                  none={t("groups.form.noJvmFlags")}
                  placeholder="-XX:+UseZGC"
                />
              )}
            </group.AppField>
            {type === "STATIC" ? (
              <group.AppField name="storageSize">
                {(field) => (
                  <field.TextField
                    optional
                    mono
                    label={t("groups.form.storage")}
                    hint={t("groups.form.storageHint")}
                  />
                )}
              </group.AppField>
            ) : null}
          </div>
        </Card>
        <Card title={t("groups.form.image")}>
          <group.Field name="image">
            {(field) => (
              <ImageOverride
                value={field.state.value}
                onChange={field.handleChange}
              />
            )}
          </group.Field>
        </Card>
      </div>
    );
  },
});

/** A custom image for the group's servers: an empty image name means OgCloud's own image. */
function ImageOverride({
  value,
  onChange,
}: {
  value: ImageView | null | undefined;
  onChange: (image: ImageView | null) => void;
}) {
  const { t } = useTranslation("web");
  return (
    <div className="flex flex-col gap-3">
      <Field
        label={t("groups.form.imageName")}
        hint={t("groups.form.imageHint")}
      >
        {(control) => (
          <Input
            {...control}
            mono
            value={value?.image ?? ""}
            placeholder={t("groups.form.imageDefault")}
            onChange={(event) =>
              onChange(
                event.target.value === ""
                  ? null
                  : {
                      image: event.target.value,
                      pullSecretRef: value?.pullSecretRef ?? null,
                    },
              )
            }
          />
        )}
      </Field>
      {value == null ? null : (
        <Field
          label={t("groups.form.pullSecret")}
          hint={t("groups.form.pullSecretHint")}
        >
          {(control) => (
            <Input
              {...control}
              mono
              value={value.pullSecretRef ?? ""}
              onChange={(event) =>
                onChange({
                  image: value.image,
                  pullSecretRef:
                    event.target.value === "" ? null : event.target.value,
                })
              }
            />
          )}
        </Field>
      )}
    </div>
  );
}

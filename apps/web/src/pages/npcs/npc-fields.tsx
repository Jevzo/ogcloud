import type {
  NpcSettings,
  SkinView,
  TransferActionView,
  TransferActionViewRoutingStrategy,
} from "@ogcloud/api-client";
import { Card, Field, Input, Select } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { useFieldContext, useFieldError, withFieldGroup } from "../../form.tsx";
import { useTextValidator } from "../../texts.ts";
import { ROUTING_STRATEGIES } from "../network/routing.ts";

// No group id can be "*" (they are DNS labels), so it stands for "no transfer" and "the network's strategy".
const NONE = "*";

/** Every setting of an NPC, in cards; the create page and an NPC's page share them (D-0210). */
export const NpcFields = withFieldGroup({
  defaultValues: {} as NpcSettings,
  props: { groupIds: [] as readonly string[] },
  render: function NpcFieldsRender({ group, groupIds }) {
    const { t } = useTranslation("web");
    const title = useTextValidator("NPC_TITLE");
    const subtitle = useTextValidator("NPC_SUBTITLE");
    const groupOptions = groupIds.map((id) => ({ value: id, label: id }));
    return (
      <div className="flex flex-col gap-6">
        <Card title={t("npcs.form.look")}>
          <div className="flex flex-col gap-3">
            <group.AppField
              name="groupId"
              validators={{
                // A new NPC has none yet; the contract's schema takes any text.
                onChange: ({ value }) =>
                  value === "" ? t("forms.choose") : undefined,
              }}
            >
              {(field) => (
                <field.SelectField
                  label={t("npcs.form.group")}
                  hint={t("npcs.form.groupHint")}
                  options={groupOptions}
                  placeholder={t("servers.request.pickGroup")}
                />
              )}
            </group.AppField>
            <group.AppField name="title" validators={title}>
              {(field) => (
                <field.TagTextFormField
                  field="NPC_TITLE"
                  label={t("npcs.form.title")}
                />
              )}
            </group.AppField>
            <group.AppField name="subtitle" validators={subtitle}>
              {(field) => (
                <field.TagTextFormField
                  field="NPC_SUBTITLE"
                  label={t("npcs.form.subtitle")}
                  hint={t("npcs.form.subtitleHint")}
                />
              )}
            </group.AppField>
            <group.AppField name="lookAtPlayers">
              {(field) => (
                <field.SwitchField
                  label={t("npcs.form.lookAt")}
                  description={t("npcs.form.lookAtHint")}
                />
              )}
            </group.AppField>
            <group.AppField
              name="skin"
              validators={{
                onChange: ({ value }) =>
                  value && (value.texture === "" || value.signature === "")
                    ? t("npcs.form.skinBoth")
                    : undefined,
              }}
            >
              {() => <SkinFields />}
            </group.AppField>
          </div>
        </Card>
        <Card title={t("npcs.form.location")}>
          <div className="grid grid-cols-3 gap-x-4 gap-y-3">
            <div className="col-span-3">
              <group.AppField name="location.world">
                {(field) => (
                  <field.TextField
                    mono
                    label={t("npcs.form.world")}
                    hint={t("npcs.form.worldHint")}
                  />
                )}
              </group.AppField>
            </div>
            {(["x", "y", "z", "yaw", "pitch"] as const).map((axis) => (
              <group.AppField key={axis} name={`location.${axis}`}>
                {(field) => (
                  <field.NumberField label={t(`npcs.form.${axis}`)} />
                )}
              </group.AppField>
            ))}
          </div>
        </Card>
        <Card title={t("npcs.form.clicks")}>
          <div className="flex flex-col gap-3">
            <p className="text-small text-text-3">
              {t("npcs.form.clicksHint")}
            </p>
            {(["rightClick", "leftClick"] as const).map((click) => (
              <group.Field key={click} name={click}>
                {(field) => (
                  <ClickFields
                    label={t(`npcs.form.${click}`)}
                    groupIds={groupIds}
                    value={field.state.value}
                    onChange={field.handleChange}
                  />
                )}
              </group.Field>
            ))}
          </div>
        </Card>
      </div>
    );
  },
});

/** A custom skin as the game signs it; without texture and signature the NPC keeps the default model. */
function SkinFields() {
  const { t } = useTranslation("web");
  const field = useFieldContext<SkinView | null | undefined>();
  const error = useFieldError();
  const { texture = "", signature = "" } = field.state.value ?? {};
  const change = (skin: SkinView) =>
    field.handleChange(
      skin.texture === "" && skin.signature === "" ? null : skin,
    );
  return (
    <div className="grid grid-cols-2 gap-4">
      <Field
        label={t("npcs.form.skinTexture")}
        hint={t("npcs.form.skinHint")}
        error={texture === "" ? error : undefined}
      >
        {(control) => (
          <Input
            {...control}
            mono
            value={texture}
            onChange={(event) =>
              change({ texture: event.target.value, signature })
            }
          />
        )}
      </Field>
      <Field
        label={t("npcs.form.skinSignature")}
        error={signature === "" ? error : undefined}
      >
        {(control) => (
          <Input
            {...control}
            mono
            value={signature}
            onChange={(event) =>
              change({ texture, signature: event.target.value })
            }
          />
        )}
      </Field>
    </div>
  );
}

/** What one click does: nothing, or move the player to a group by a strategy. */
function ClickFields({
  label,
  groupIds,
  value,
  onChange,
}: {
  label: string;
  groupIds: readonly string[];
  value: TransferActionView | null | undefined;
  onChange: (action: TransferActionView | null) => void;
}) {
  const { t } = useTranslation("web");
  // The target that is set stays in view for a role that may not read the groups.
  const targets =
    value == null || groupIds.includes(value.groupId)
      ? groupIds
      : [...groupIds, value.groupId];
  return (
    <div className="grid grid-cols-2 gap-4">
      <Field label={label}>
        {(control) => (
          <Select
            {...control}
            options={[
              { value: NONE, label: t("npcs.form.nothing") },
              ...targets.map((id) => ({
                value: id,
                label: t("npcs.form.moveTo", { group: id }),
              })),
            ]}
            value={value?.groupId ?? NONE}
            onValueChange={(groupId) =>
              onChange(
                groupId === NONE
                  ? null
                  : {
                      groupId,
                      routingStrategy: value?.routingStrategy ?? null,
                    },
              )
            }
          />
        )}
      </Field>
      <Field label={t("npcs.form.strategy")}>
        {(control) => (
          <Select
            {...control}
            disabled={value == null}
            options={[
              { value: NONE, label: t("npcs.form.networkStrategy") },
              ...ROUTING_STRATEGIES.map((strategy) => ({
                value: strategy,
                label: t(`network.routing.names.${strategy}`),
              })),
            ]}
            value={value?.routingStrategy ?? NONE}
            onValueChange={(strategy) =>
              value == null
                ? undefined
                : onChange({
                    groupId: value.groupId,
                    routingStrategy:
                      strategy === NONE
                        ? null
                        : (strategy as TransferActionViewRoutingStrategy),
                  })
            }
          />
        )}
      </Field>
    </div>
  );
}

import type { NpcSettings } from "@ogcloud/api-client";
import { getNpcListQueryKey, useNpcCreate } from "@ogcloud/api-client/react";
import { NpcCreateBody } from "@ogcloud/api-client/zod";
import { useToast } from "@ogcloud/ui";
import { useStore } from "@tanstack/react-form";
import { useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { z } from "zod";
import { CreatePage } from "../../editing.tsx";
import { useFailureToast } from "../../errors.ts";
import { contractSchema, countChanges, useAppForm } from "../../form.tsx";
import { LookCard } from "../../look-card.tsx";
import { invalidatePaths } from "../../queries.ts";
import { useBackendGroupIds } from "../groups/group-ids.ts";
import { NpcFields } from "./npc-fields.tsx";
import { NpcLook } from "./npc-look.tsx";

const CreateForm = contractSchema<{ settings: NpcSettings }>(
  z.object({ settings: NpcCreateBody }),
);
// Where NPCs usually stand: a lobby's spawn; most are placed in game with /ogcloud npc instead (D-0129).
const SPAWN_HEIGHT = 64;
const NEW_NPC: NpcSettings = {
  groupId: "",
  location: {
    world: "world",
    x: 0.5,
    y: SPAWN_HEIGHT,
    z: 0.5,
    yaw: 0,
    pitch: 0,
  },
  title: "",
  subtitle: "",
  skin: null,
  lookAtPlayers: true,
  leftClick: null,
  rightClick: null,
};

/** A new NPC from the dashboard, for when its place is known; it appears on every server of its group. */
export function NpcCreatePage() {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  const navigate = useNavigate();
  const client = useQueryClient();
  const groupIds = useBackendGroupIds();
  const create = useNpcCreate({
    mutation: {
      onSettled: () => invalidatePaths(client, [getNpcListQueryKey()[0]]),
    },
  });
  const form = useAppForm({
    defaultValues: { settings: NEW_NPC },
    validators: { onChange: CreateForm },
    // As in useSettingsForm: creating waits for a text check that is still running.
    canSubmitWhenInvalid: true,
    onSubmit: ({ value }) =>
      create.mutateAsync({ data: value.settings }).then((answer) => {
        toast({ message: t("npcs.create.done") });
        void navigate({
          to: "/npcs/$npcId",
          params: { npcId: answer.data.id },
          ignoreBlocker: true,
        });
      }, failed),
  });
  const submitting = useStore(form.store, (state) => state.isSubmitting);

  return (
    <CreatePage
      title={t("npcs.create.title")}
      form={form}
      filled={() => countChanges(NEW_NPC, form.state.values.settings) > 0}
      submitting={submitting}
      submitLabel={t("npcs.create.submit")}
      onCancel={() => void navigate({ to: "/npcs" })}
      aside={
        <LookCard>
          <form.Subscribe
            selector={(state) => [
              state.values.settings.title,
              state.values.settings.subtitle,
            ]}
          >
            {([title = "", subtitle = ""]) => (
              <NpcLook title={title} subtitle={subtitle} />
            )}
          </form.Subscribe>
        </LookCard>
      }
    >
      <NpcFields form={form} fields="settings" groupIds={groupIds} />
    </CreatePage>
  );
}

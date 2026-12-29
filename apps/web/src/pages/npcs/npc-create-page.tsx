import type { NpcSettings } from "@ogcloud/api-client";
import { getNpcListQueryKey, useNpcCreate } from "@ogcloud/api-client/react";
import { NpcCreateBody } from "@ogcloud/api-client/zod";
import { useNavigate } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { z } from "zod";
import { CreatePage, useCreateForm } from "../../editing.tsx";
import { contractSchema } from "../../form.tsx";
import { LookCard } from "../../look-card.tsx";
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
  const navigate = useNavigate();
  const groupIds = useBackendGroupIds();
  const { mutateAsync } = useNpcCreate();
  const { form, ...state } = useCreateForm({
    empty: NEW_NPC,
    schema: CreateForm,
    create: (data) => mutateAsync({ data }),
    listPath: getNpcListQueryKey()[0],
    done: t("npcs.create.done"),
    onCreated: ({ data: { id } }) =>
      void navigate({
        to: "/npcs/$npcId",
        params: { npcId: id },
        ignoreBlocker: true,
      }),
  });

  return (
    <CreatePage
      title={t("npcs.create.title")}
      {...state}
      form={form}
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

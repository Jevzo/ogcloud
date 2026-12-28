import type { NpcSettings, NpcView } from "@ogcloud/api-client";
import {
  getNpcGetQueryKey,
  getNpcListQueryKey,
  useNpcGet,
  useNpcUpdate,
} from "@ogcloud/api-client/react";
import { NpcUpdateBody } from "@ogcloud/api-client/zod";
import { useStore } from "@tanstack/react-form";
import { useParams } from "@tanstack/react-router";
import { Bot } from "lucide-react";
import { useTranslation } from "react-i18next";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import {
  EditorForm,
  EditorPage,
  RecordHeader,
  useDetailSave,
} from "../../editing.tsx";
import { settingsSchema, useViewSettingsForm } from "../../form.tsx";
import { IdentityCard } from "../../identity-card.tsx";
import { LookCard } from "../../look-card.tsx";
import { useCan } from "../../permissions.ts";
import { placeholderNpc } from "../../placeholders.ts";
import { useBackendGroupIds } from "../groups/group-ids.ts";
import { useDeleteNpc } from "./npc-delete.tsx";
import { NpcFields } from "./npc-fields.tsx";
import { NpcLook } from "./npc-look.tsx";

const SettingsForm = settingsSchema<NpcSettings>(NpcUpdateBody);

/** One NPC's page: its look, place and clicks edited in place, its nametag previewed beside them. */
export function NpcPage() {
  const { npcId } = useParams({ from: "/app/npcs/$npcId" });
  const npc = useNpcGet(npcId);
  return (
    <DetailPage
      area="npcs"
      icon={Bot}
      query={npc}
      subject={npc.data?.data}
      placeholder={placeholderNpc}
      idOf={({ id }) => id}
    >
      {(view) => <NpcEditor view={view} />}
    </DetailPage>
  );
}

function NpcEditor({ view }: { view: NpcView }) {
  const { t } = useTranslation("web");
  const canWrite = useCan("npcs:write");
  const groupIds = useBackendGroupIds();
  const update = useNpcUpdate();
  const outcome = useDetailSave<NpcView>(
    getNpcGetQueryKey(view.id),
    getNpcListQueryKey()[0],
  );
  const remove = useDeleteNpc(useLeaveDeleted("/npcs"));
  const { form, changes, saving } = useViewSettingsForm({
    view,
    schema: SettingsForm,
    save: (data, { id }) => update.mutateAsync({ id, data }),
    ...outcome,
  });
  const look = useStore(form.store, (state) => ({
    title: state.values.settings.title,
    subtitle: state.values.settings.subtitle,
  }));

  return (
    <EditorPage>
      <RecordHeader
        title={t("npcs.detail.title", { group: view.settings.groupId })}
        remove={canWrite ? remove.itemFor(view) : undefined}
      />
      <EditorForm
        form={form}
        canWrite={canWrite}
        changes={changes}
        saving={saving}
        aside={
          <>
            <LookCard>
              <NpcLook title={look.title} subtitle={look.subtitle} />
            </LookCard>
            <IdentityCard label={t("npcs.detail.id")} id={view.id} />
          </>
        }
      >
        <NpcFields form={form} fields="settings" groupIds={groupIds} />
      </EditorForm>
      {remove.dialog}
    </EditorPage>
  );
}

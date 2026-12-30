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
import { CommandsCard } from "../../commands-card.tsx";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import { RecordEditor, useRecordForm } from "../../editing.tsx";
import { settingsSchema } from "../../form.tsx";
import { IdentityCard } from "../../identity-card.tsx";
import { LookCard } from "../../look-card.tsx";
import { useCan } from "../../permissions.ts";
import { placeholderNpc } from "../../placeholders.ts";
import { useBackendGroupIds } from "../groups/group-ids.ts";
import { useDeleteNpc } from "./npc-delete.tsx";
import { NpcFields } from "./npc-fields.tsx";
import { NpcLook } from "./npc-look.tsx";
import { useNpcNames } from "./npc-name.ts";

const SettingsForm = settingsSchema<NpcSettings>(NpcUpdateBody);

/** One NPC's page: its look, place and clicks edited in place, its nametag previewed beside them. */
export function NpcPage() {
  const { npcId } = useParams({ from: "/app/npcs/$npcId" });
  const npc = useNpcGet(npcId);
  const view = npc.data?.data;
  const { nameOf, pending } = useNpcNames(view === undefined ? [] : [view]);
  return (
    <DetailPage
      area="npcs"
      icon={Bot}
      query={npc}
      subject={view}
      placeholder={placeholderNpc}
      idOf={({ id }) => id}
      waits={pending}
    >
      {(shown) => <NpcEditor view={shown} nameOf={nameOf} />}
    </DetailPage>
  );
}

function NpcEditor({
  view,
  nameOf,
}: {
  view: NpcView;
  nameOf: (npc: NpcView) => string;
}) {
  const { t } = useTranslation("web");
  const canWrite = useCan("npcs:write");
  const groupIds = useBackendGroupIds();
  const update = useNpcUpdate();
  const remove = useDeleteNpc(nameOf, useLeaveDeleted("/npcs"));
  const { form, ...edits } = useRecordForm({
    view,
    schema: SettingsForm,
    save: (data, { id }) => update.mutateAsync({ id, data }),
    queryKey: getNpcGetQueryKey(view.id),
    listPath: getNpcListQueryKey()[0],
  });
  const look = useStore(form.store, (state) => ({
    title: state.values.settings.title,
    subtitle: state.values.settings.subtitle,
  }));

  return (
    <RecordEditor
      title={nameOf(view)}
      record={view}
      remove={remove}
      {...edits}
      form={form}
      canWrite={canWrite}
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
      {canWrite ? (
        <CommandsCard
          hint={t("npcs.commands.hint")}
          commands={(["teleport", "movehere"] as const).map((command) => ({
            label: t(`npcs.commands.${command}`),
            command: `npc ${command} ${view.id}`,
          }))}
        />
      ) : null}
    </RecordEditor>
  );
}

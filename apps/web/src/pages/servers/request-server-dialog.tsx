import {
  getOverviewGetQueryKey,
  getServerListQueryKey,
  useOverviewGet,
  useServerRequest,
} from "@ogcloud/api-client/react";
import { ActionDialog, useOnOpen } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { useCan } from "../../permissions.ts";
import { invalidatePaths } from "../../queries.ts";
import { GroupSelectField } from "../groups/group-select-field.tsx";
import { StartNote } from "../groups/start-notes.tsx";
import { EulaNote } from "../network/eula-note.tsx";

interface RequestServerDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  /** The groups to choose from; a single one is chosen already. */
  groupIds: readonly string[];
}

/** Asks for one more server of a group, and says beforehand what would keep it from starting (D-0075, D-0101). */
export function RequestServerDialog({
  open,
  onOpenChange,
  groupIds,
}: RequestServerDialogProps) {
  const { t } = useTranslation("web");
  const client = useQueryClient();
  const only = groupIds.length === 1 ? groupIds[0] : undefined;
  const [picked, setGroup] = useState<string>();
  useOnOpen(open, () => {
    setGroup(undefined);
  });
  const group = picked ?? only;
  const overview = useOverviewGet({
    query: { enabled: useCan("overview:read") && open },
  });
  const live = overview.data?.data.groups.find(({ id }) => id === group);
  const eulaMissing = overview.data?.data.eulaAccepted === false;
  const taken =
    live?.type === "STATIC" && live.running + live.pending > 0
      ? t("servers.request.taken")
      : undefined;
  const request = useServerRequest({
    mutation: {
      onSettled: () =>
        invalidatePaths(client, [
          getServerListQueryKey()[0],
          getOverviewGetQueryKey()[0],
        ]),
    },
  });

  const send = useSend(request.mutateAsync, {
    record: ({ data }) => data.groupId,
    done: (_, { data }) => t("servers.request.done", { group: data.groupId }),
  });

  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("servers.request.title")}
      description={t(
        live?.crashLoopPaused === true
          ? "servers.request.descriptionPaused"
          : live?.type === "STATIC"
            ? "servers.request.descriptionStatic"
            : "servers.request.description",
      )}
      submitLabel={t("servers.request.submit")}
      onSubmit={() =>
        group === undefined ? undefined : send({ data: { groupId: group } })
      }
      problems={{
        group:
          group === undefined
            ? t("actions.choose")
            : eulaMissing
              ? t("servers.request.eula")
              : taken,
      }}
    >
      <GroupSelectField
        name="group"
        label={t("fields.group")}
        groupIds={groupIds}
        value={group}
        onValueChange={setGroup}
        error={taken}
      />
      {eulaMissing ? <EulaNote /> : null}
      {live === undefined ? null : <StartNote group={live} />}
    </ActionDialog>
  );
}

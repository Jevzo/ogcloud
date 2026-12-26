import {
  getOverviewGetQueryKey,
  getServerListQueryKey,
  useOverviewGet,
  useServerRequest,
} from "@ogcloud/api-client/react";
import { Note, useToast } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { OctagonPause } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionDialog, useOnOpen } from "../../action-dialog.tsx";
import { useFailureToast } from "../../errors.ts";
import { useCan } from "../../permissions.ts";
import { invalidatePaths } from "../../queries.ts";
import { GroupSelectField } from "../groups/group-select-field.tsx";

interface RequestServerDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  /** The groups to choose from; a single one is chosen already. */
  groupIds: readonly string[];
}

/** Asks the controller for one more server of a group; it starts when the provisioner gets to it (D-0075). */
export function RequestServerDialog({
  open,
  onOpenChange,
  groupIds,
}: RequestServerDialogProps) {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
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

  const submit = () => {
    if (group === undefined) return;
    request.mutate(
      { data: { groupId: group } },
      {
        onSuccess: () => {
          toast({ message: t("servers.request.done", { group }) });
          onOpenChange(false);
        },
        onError: failed,
      },
    );
  };

  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("servers.request.title")}
      description={t("servers.request.description")}
      submitLabel={t("servers.request.submit")}
      onSubmit={submit}
      problems={{
        group: group === undefined ? t("forms.choose") : taken,
      }}
      busy={request.isPending}
    >
      <GroupSelectField
        name="group"
        label={t("servers.request.group")}
        groupIds={groupIds}
        value={group}
        onValueChange={setGroup}
        error={taken}
      />
      {live?.crashLoopPaused === true ? (
        <Note tone="warning" icon={OctagonPause}>
          {t("servers.request.paused")}
        </Note>
      ) : null}
    </ActionDialog>
  );
}

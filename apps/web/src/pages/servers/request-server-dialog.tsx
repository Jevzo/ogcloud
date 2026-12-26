import {
  getOverviewGetQueryKey,
  getServerListQueryKey,
  useServerRequest,
} from "@ogcloud/api-client/react";
import { useToast } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionDialog, useOnOpen } from "../../action-dialog.tsx";
import { useFailureToast } from "../../errors.ts";
import { invalidatePaths } from "../../queries.ts";
import { GroupSelectField } from "../groups/group-select-field.tsx";

interface RequestServerDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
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
  const [group, setGroup] = useState<string>();
  useOnOpen(open, () => {
    setGroup(undefined);
  });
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
        group: group === undefined ? t("forms.choose") : undefined,
      }}
      busy={request.isPending}
    >
      <GroupSelectField
        name="group"
        label={t("servers.request.group")}
        groupIds={groupIds}
        value={group}
        onValueChange={setGroup}
      />
    </ActionDialog>
  );
}

import { useServerList } from "@ogcloud/api-client/react";
import { Combobox, Segmented } from "@ogcloud/ui";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionDialog, useOnOpen } from "../../action-dialog.tsx";
import { CheckedField } from "../../check.tsx";
import { useCan } from "../../permissions.ts";
import { GroupSelectField } from "../groups/group-select-field.tsx";

type Target = "group" | "server";

/** Where players go: a group, placed by the network's routing strategy, or one server (D-0101). */
export type Destination = { groupId: string } | { serverId: string };

interface MoveDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  description: string;
  submitLabel: string;
  groupIds: readonly string[];
  /** The server the players leave, which is no destination. */
  fromServerId?: string | undefined;
  busy: boolean;
  /** `name` is the destination's, for telling where they went. */
  onMove: (to: Destination, name: string) => void;
}

/** Asks where to move one player or everyone on a server. */
export function MoveDialog({
  open,
  onOpenChange,
  title,
  description,
  submitLabel,
  groupIds,
  fromServerId,
  busy,
  onMove,
}: MoveDialogProps) {
  const { t } = useTranslation("web");
  const canPickServer = useCan("servers:read");
  // Players can only join a running backend.
  const servers = useServerList(
    { state: "RUNNING" },
    { query: { enabled: canPickServer && open } },
  ).data?.data.filter(
    (server) => server.groupType !== "PROXY" && server.id !== fromServerId,
  );
  const [target, setTarget] = useState<Target>("group");
  const [group, setGroup] = useState<string>();
  const [serverId, setServerId] = useState<string>();
  useOnOpen(open, () => {
    setTarget("group");
    setGroup(undefined);
    setServerId(undefined);
  });
  const server = servers?.find((candidate) => candidate.id === serverId);

  const submit = () => {
    if (target === "group") {
      if (group !== undefined) onMove({ groupId: group }, group);
    } else if (server !== undefined) {
      onMove({ serverId: server.id }, server.displayName);
    }
  };

  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={title}
      description={description}
      submitLabel={submitLabel}
      onSubmit={submit}
      problems={{
        destination:
          (target === "group" ? group : server) === undefined
            ? t("forms.choose")
            : undefined,
      }}
      busy={busy}
    >
      {canPickServer ? (
        <Segmented
          label={t("players.transfer.to")}
          options={[
            { value: "group", label: t("players.transfer.group") },
            { value: "server", label: t("players.transfer.server") },
          ]}
          value={target}
          onValueChange={setTarget}
        />
      ) : null}
      {target === "group" ? (
        <GroupSelectField
          name="destination"
          label={t("players.transfer.group")}
          groupIds={groupIds}
          value={group}
          onValueChange={setGroup}
        />
      ) : (
        <CheckedField name="destination" label={t("players.transfer.server")}>
          {(control) => (
            <Combobox
              {...control}
              mono
              options={(servers ?? []).map((candidate) => ({
                value: candidate.id,
                label: candidate.displayName,
                hint: candidate.groupId,
              }))}
              value={server?.id}
              onValueChange={setServerId}
              placeholder={t("players.transfer.pickServer")}
            />
          )}
        </CheckedField>
      )}
    </ActionDialog>
  );
}

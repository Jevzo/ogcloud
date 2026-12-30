import type { ConsoleCommandRequestTarget } from "@ogcloud/api-client";
import { useCommandRun } from "@ogcloud/api-client/react";
import {
  ActionDialog,
  CheckedField,
  Input,
  Segmented,
  TypedName,
  useOnOpen,
} from "@ogcloud/ui";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { GroupSelectField } from "../groups/group-select-field.tsx";

/** Who a console command goes to: a fixed server, or a choice the dialog offers. */
type CommandTarget =
  | { kind: "server"; id: string; name: string }
  | { kind: "choose"; groupIds: readonly string[] };

interface CommandDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  target: CommandTarget;
}

type Scope = Exclude<ConsoleCommandRequestTarget, "SERVER">;

/**
 * Runs a console command on one server, a group's servers or every server (D-0101); output stays in the logs. It starts
 * without a target, and every server at once needs a typed name (D-0332).
 */
export function CommandDialog({
  open,
  onOpenChange,
  target,
}: CommandDialogProps) {
  const { t } = useTranslation("web");
  const [scope, setScope] = useState<Scope>();
  const [group, setGroup] = useState<string>();
  const [command, setCommand] = useState("");
  const [typed, setTyped] = useState("");
  useOnOpen(open, () => {
    setScope(undefined);
    setGroup(undefined);
    setCommand("");
    setTyped("");
  });
  const choosing = target.kind === "choose";
  const everywhere = choosing && scope === "ALL";
  const network = t("network.typed");
  const run = useSend(useCommandRun().mutateAsync, {
    record: ({ data: { id } }) =>
      target.kind === "server" ? target.name : (id ?? network),
    done: t("servers.command.sent"),
  });

  const receiver =
    target.kind === "server"
      ? { target: "SERVER" as const, id: target.id }
      : scope === "GROUP" && group !== undefined
        ? { target: "GROUP" as const, id: group }
        : scope === "ALL"
          ? { target: "ALL" as const, id: null }
          : undefined;

  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={
        target.kind === "server"
          ? t("servers.command.titleFor", { name: target.name })
          : t("servers.command.title")
      }
      description={t("servers.command.description")}
      submitLabel={t("servers.command.submit")}
      onSubmit={() =>
        receiver === undefined
          ? undefined
          : run({ data: { ...receiver, command: command.trim() } })
      }
      problems={{
        scope:
          choosing && scope === undefined
            ? t("servers.command.pickScope")
            : undefined,
        group:
          choosing && scope === "GROUP" && group === undefined
            ? t("actions.choose")
            : undefined,
        command: command.trim() === "" ? t("forms.required") : undefined,
      }}
      disabled={everywhere && typed !== network}
      kind={everywhere ? "danger" : "primary"}
    >
      {choosing ? (
        <>
          <CheckedField name="scope" label={t("servers.command.scope")}>
            {(control) => (
              <Segmented
                {...control}
                label={t("servers.command.scope")}
                options={[
                  { value: "GROUP", label: t("servers.command.group") },
                  { value: "ALL", label: t("servers.command.all") },
                ]}
                value={scope}
                onValueChange={setScope}
              />
            )}
          </CheckedField>
          {scope === "GROUP" ? (
            <GroupSelectField
              name="group"
              label={t("fields.group")}
              groupIds={target.groupIds}
              value={group}
              onValueChange={setGroup}
            />
          ) : null}
        </>
      ) : null}
      <CheckedField
        name="command"
        label={t("servers.command.command")}
        hint={t("servers.command.hint")}
      >
        {(control) => (
          <Input
            {...control}
            mono
            autoComplete="off"
            spellCheck={false}
            placeholder={t("servers.command.placeholder")}
            value={command}
            onChange={(event) => setCommand(event.target.value)}
          />
        )}
      </CheckedField>
      {everywhere ? (
        <TypedName name={network} value={typed} onChange={setTyped} />
      ) : null}
    </ActionDialog>
  );
}

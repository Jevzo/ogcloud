import type { CaseView } from "@ogcloud/api-client";
import {
  getCaseListQueryKey,
  useCaseAssign,
  useCaseAssignees,
  useCaseClose,
  useCaseDelete,
  useCaseJoin,
  useCaseRelease,
  useCaseTake,
} from "@ogcloud/api-client/react";
import {
  ActionDialog,
  CheckedField,
  type MenuItem,
  Segmented,
  Select,
  useOnOpen,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import {
  CircleCheck,
  Hand,
  type LucideIcon,
  Undo2,
  UserRoundPen,
  UserRoundSearch,
} from "lucide-react";
import { type ReactNode, useCallback, useState } from "react";
import { useTranslation } from "react-i18next";
import { useDeleteRecord } from "../../delete-action.tsx";
import { loadFailure, useSend } from "../../errors.ts";
import { LoadFailed } from "../../load-failed.tsx";
import { usePendingAction } from "../../pending-action.ts";
import { useCan, useMe, useOwnActor } from "../../permissions.ts";
import { invalidatePaths } from "../../queries.ts";
import { useModeratorName } from "../moderation/punishment-look.tsx";
import { CASE_OUTCOMES, type CaseOutcome, caseName } from "./case-look.tsx";

const [CASES] = getCaseListQueryKey();

/** Reads every case again, after one of them changed. */
export function useRereadCases(): () => Promise<void> {
  const client = useQueryClient();
  return useCallback(() => invalidatePaths(client, [CASES]), [client]);
}

/** Stands in menus as well as on buttons, which need its icon. */
type CaseAction = MenuItem & { icon: LucideIcon };

interface CaseActions {
  /** Taking a case nobody works on. */
  take: (view: CaseView) => CaseAction | undefined;
  /** Closing one's own case. */
  close: (view: CaseView) => CaseAction | undefined;
  /** Bringing one's own Minecraft account to the player, unseen. */
  join: (view: CaseView) => CaseAction | undefined;
  /** What is done less often: giving it back or on, taking it from somebody, deleting it. */
  others: (view: CaseView) => MenuItem[][];
  /** Asks what came of the case, with an answer to begin with. */
  askToClose: (view: CaseView, outcome?: CaseOutcome) => void;
  dialogs: ReactNode;
}

/**
 * Work on a case, for those who may: one moderator at a time, whom only those who set moderation up can overrule
 * (D-0363).
 */
export function useCaseActions(onDeleted?: () => void): CaseActions {
  const { t } = useTranslation("web");
  const reread = useRereadCases();
  const me = useMe();
  const canWrite = useCan("moderation:write");
  const overrules = useCan("moderation:configure");
  const take = useCaseTake({ mutation: { onSettled: reread } });
  const release = useCaseRelease({ mutation: { onSettled: reread } });
  const join = useCaseJoin();
  const takeIt = useSend(({ id }: CaseView) => take.mutateAsync({ id }), {
    done: (_, view) => t("cases.take.done", { name: caseName(view) }),
  });
  const giveBack = useSend(({ id }: CaseView) => release.mutateAsync({ id }), {
    done: (_, view) => t("cases.release.done", { name: caseName(view) }),
  });
  const joinThem = useSend(({ id }: CaseView) => join.mutateAsync({ id }), {
    done: (_, { playerName: name }) => t("cases.join.done", { name }),
  });
  const remove = useCaseDelete();
  const pending = usePendingAction<
    "close" | "assign",
    { view: CaseView; answer?: CaseOutcome | undefined }
  >();
  const deletion = useDeleteRecord<CaseView>({
    label: t("cases.delete.action"),
    name: caseName,
    description: t("cases.delete.description"),
    remove: ({ id }) => remove.mutateAsync({ id }),
    listPaths: [CASES],
    onDeleted,
  });

  const askToClose = (view: CaseView, answer?: CaseOutcome) =>
    pending.open("close", { view, answer });
  const others = (view: CaseView): MenuItem[][] => {
    const theirs = view.mine || overrules;
    const taken = canWrite && view.state === "TAKEN";
    const work: MenuItem[] = [
      ...(taken && !view.mine && overrules
        ? [
            {
              label: t("cases.take.over"),
              icon: Hand,
              onSelect: () => takeIt(view),
            },
          ]
        : []),
      ...(canWrite && (view.state === "OPEN" || (taken && theirs))
        ? [
            {
              label: t("cases.assign.action"),
              icon: UserRoundPen,
              onSelect: () => pending.open("assign", { view }),
            },
          ]
        : []),
      ...(taken && theirs
        ? [
            {
              label: t("cases.release.action"),
              icon: Undo2,
              onSelect: () => giveBack(view),
            },
          ]
        : []),
    ];
    return [work, overrules ? [deletion.itemFor(view)] : []];
  };

  const { target } = pending;
  return {
    take: (view) =>
      canWrite && view.state === "OPEN"
        ? {
            label: t("cases.take.action"),
            icon: Hand,
            inline: true,
            onSelect: () => takeIt(view),
          }
        : undefined,
    close: (view) =>
      canWrite && view.state === "TAKEN" && view.mine
        ? {
            label: t("cases.close.action"),
            icon: CircleCheck,
            onSelect: () => askToClose(view),
          }
        : undefined,
    join: (view) =>
      canWrite && view.state !== "CLOSED" && me.linkedPlayerUuid != null
        ? {
            label: t("cases.join.action"),
            icon: UserRoundSearch,
            onSelect: () => joinThem(view),
          }
        : undefined,
    others,
    askToClose,
    dialogs: (
      <>
        {target === undefined ? null : (
          <>
            <CloseDialog
              open={pending.isOpen("close")}
              onOpenChange={pending.onOpenChange}
              view={target.view}
              answer={target.answer}
            />
            <AssignDialog
              open={pending.isOpen("assign")}
              onOpenChange={pending.onOpenChange}
              view={target.view}
            />
          </>
        )}
        {deletion.dialog}
      </>
    ),
  };
}

interface DialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  view: CaseView;
}

/** What came of a case, and what whoever reported it hears of that. */
function CloseDialog({
  open,
  onOpenChange,
  view,
  answer,
}: DialogProps & { answer: CaseOutcome | undefined }) {
  const { t } = useTranslation("web");
  const close = useCaseClose({ mutation: { onSettled: useRereadCases() } });
  const [outcome, setOutcome] = useState<CaseOutcome | undefined>(answer);
  useOnOpen(open, () => setOutcome(answer));
  const name = caseName(view);
  const send = useSend(close.mutateAsync, {
    done: t("cases.close.done", { name }),
  });
  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("cases.close.title", { name })}
      submitLabel={t("cases.close.action")}
      problems={{
        outcome: outcome === undefined ? t("forms.choose") : undefined,
      }}
      onSubmit={() =>
        outcome === undefined
          ? undefined
          : send({ id: view.id, data: { outcome } })
      }
    >
      <CheckedField name="outcome" label={t("cases.close.outcome")}>
        {(control) => (
          <Segmented
            {...control}
            label={t("cases.close.outcome")}
            options={CASE_OUTCOMES.map((value) => ({
              value,
              label: t(`cases.standing.${value}`),
            }))}
            value={outcome}
            onValueChange={setOutcome}
          />
        )}
      </CheckedField>
      <p aria-live="polite" className="text-text-2">
        {outcome === undefined
          ? t("cases.close.hint")
          : t(`cases.close.heard.${outcome}`)}
      </p>
    </ActionDialog>
  );
}

/** Hands a case to somebody else of the team, those who are around first. */
function AssignDialog({ open, onOpenChange, view }: DialogProps) {
  const { t } = useTranslation("web");
  const moderatorName = useModeratorName();
  const own = useOwnActor();
  const assignees = useCaseAssignees(view.id, {
    query: { enabled: open, staleTime: 0 },
  });
  const assign = useCaseAssign({ mutation: { onSettled: useRereadCases() } });
  const send = useSend(assign.mutateAsync, {
    done: ({ data: { holder } }) =>
      t("cases.assign.done", {
        name: caseName(view),
        who: holder == null ? "" : moderatorName(holder),
      }),
  });
  const [chosen, setChosen] = useState<string>();
  useOnOpen(open, () => setChosen(undefined));
  // Neither whoever has it already nor oneself, who takes it.
  const others = [view.holder?.actor, own];
  const people = (assignees.data?.data ?? [])
    .filter(({ who }) => !others.includes(who.actor))
    .toSorted((a, b) => Number(b.around) - Number(a.around));
  const failure = loadFailure(assignees, t);
  const nobody = assignees.data !== undefined && people.length === 0;
  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("cases.assign.title", { name: caseName(view) })}
      submitLabel={t("cases.assign.action")}
      problems={{ who: chosen === undefined ? t("forms.choose") : undefined }}
      disabled={people.length === 0}
      onSubmit={() =>
        chosen === undefined
          ? undefined
          : send({ id: view.id, data: { assignee: chosen } })
      }
    >
      {failure !== undefined ? (
        <LoadFailed failure={failure} />
      ) : nobody ? (
        <p className="text-text-2">{t("cases.assign.nobody")}</p>
      ) : (
        <CheckedField name="who" label={t("cases.assign.who")}>
          {(control) => (
            <Select
              {...control}
              placeholder={t("cases.assign.pick")}
              disabled={assignees.isPending}
              options={people.map(({ who, around }) => ({
                value: who.actor,
                label: moderatorName(who),
                hint: around ? t("cases.assign.around") : undefined,
              }))}
              value={chosen}
              onValueChange={setChosen}
            />
          )}
        </CheckedField>
      )}
    </ActionDialog>
  );
}

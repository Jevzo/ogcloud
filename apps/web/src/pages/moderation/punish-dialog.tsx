import type { PunishmentChoiceView, PunishRequest } from "@ogcloud/api-client";
import {
  usePunishmentChoices,
  usePunishmentCreate,
} from "@ogcloud/api-client/react";
import { punishmentCreateBodyCustomOneReasonMax } from "@ogcloud/api-client/zod";
import {
  ActionDialog,
  CheckedField,
  Input,
  Segmented,
  Select,
  useOnOpen,
  useToast,
} from "@ogcloud/ui";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { loadFailure, useFailureToast } from "../../errors.ts";
import { useFormat } from "../../format.ts";
import { LoadFailed } from "../../load-failed.tsx";
import { isLength, LengthInput } from "./length-input.tsx";
import {
  lengthOf,
  type PunishmentKind,
  sentenceKey,
  useLengthText,
} from "./punishment-look.tsx";
import { useRereadPunishments } from "./punishment-queries.ts";
import { usePunishmentRights } from "./punishment-rights.ts";

type Mode = "template" | "own";

interface Own {
  kind: PunishmentKind | undefined;
  reason: string;
  /** In seconds; null never ends. */
  length: number | null;
}

const DAY_SECONDS = 86_400;
const SECOND_MS = 1_000;
const NOTHING: Own = { kind: undefined, reason: "", length: DAY_SECONDS };

/** What pressing the button would do. */
interface Sentence {
  kind: PunishmentKind;
  length: number | null;
  request: PunishRequest;
}

interface PunishDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  player: { uuid: string; name: string; online: boolean };
  /** Once it is given and the dialog is on its way out. */
  onPunished?: () => void;
}

/** Mutes, kicks or bans a player: by a template, which knows the length, or for a reason and length of one's own (D-0364). */
export function PunishDialog({
  open,
  onOpenChange,
  player,
  onPunished,
}: PunishDialogProps) {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  const format = useFormat();
  const lengthText = useLengthText();
  const reread = useRereadPunishments();
  const punish = usePunishmentCreate({ mutation: { onSettled: reread } });
  const rights = usePunishmentRights();
  const kinds = rights.kindsFor(player);
  // What a colleague gave since counts, so opening asks anew; what this one gives must not change its own words.
  const choices = usePunishmentChoices(player.uuid, {
    query: {
      enabled: open && !punish.isPending && !punish.isSuccess,
      staleTime: 0,
    },
  });
  const [picked, setMode] = useState<Mode>();
  const [templateId, setTemplate] = useState<string>();
  const [own, setOwn] = useState<Own>(NOTHING);
  useOnOpen(open, () => {
    punish.reset();
    setMode(undefined);
    setTemplate(undefined);
    setOwn(NOTHING);
  });

  const templates = (choices.data?.data ?? []).filter(({ kind }) =>
    kinds.includes(kind),
  );
  const chosen = templates.find((choice) => choice.templateId === templateId);
  const failure = loadFailure(choices, t);
  // A network without templates leaves nothing to choose but one's own words.
  const none = templates.length === 0 && choices.data !== undefined;
  const mode = !rights.custom
    ? "template"
    : (picked ?? (none ? "own" : "template"));
  const kind = own.kind ?? (kinds.length === 1 ? kinds[0] : undefined);
  const sentence = mode === "template" ? byTemplate(chosen) : byHand(kind, own);
  const templateProblem =
    chosen === undefined
      ? t("forms.choose")
      : chosen.running
        ? t("punishments.punish.stillRuns", {
            template: chosen.name,
            name: player.name,
          })
        : undefined;
  const inWords = (
    text: "done" | "confirm",
    kind: PunishmentKind,
    length: number | null,
  ) =>
    t(`punishments.${text}.${sentenceKey(kind, length)}`, {
      name: player.name,
      length: lengthText(length),
      until: format.dateTime(new Date(Date.now() + (length ?? 0) * SECOND_MS)),
    });

  const submit = () => {
    if (sentence === undefined) return;
    punish.mutate(
      { uuid: player.uuid, data: sentence.request },
      {
        onSuccess: ({ data: given }) => {
          toast({ message: inWords("done", given.kind, lengthOf(given)) });
          onOpenChange(false);
          onPunished?.();
        },
        onError: failed,
      },
    );
  };

  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("punishments.punish.title", { name: player.name })}
      submitLabel={
        sentence === undefined
          ? t("players.actions.punish")
          : t(`punishments.verb.${sentence.kind}`)
      }
      problems={
        mode === "template"
          ? { template: templateProblem }
          : {
              kind: kind === undefined ? t("forms.choose") : undefined,
              reason:
                own.reason.trim() === "" ? t("forms.required") : undefined,
              length:
                kind === "KICK" || isLength(own.length)
                  ? undefined
                  : t("punishments.length.missing"),
            }
      }
      disabled={mode === "template" && templates.length === 0}
      busy={punish.isPending}
      kind="danger"
      onSubmit={submit}
    >
      {rights.custom ? (
        <Segmented
          label={t("punishments.punish.by")}
          options={[
            { value: "template", label: t("punishments.punish.template") },
            { value: "own", label: t("punishments.punish.own") },
          ]}
          value={mode}
          onValueChange={setMode}
        />
      ) : null}
      {mode === "template" ? (
        failure !== undefined ? (
          <LoadFailed failure={failure} />
        ) : none ? (
          <p className="text-text-2">{t("punishments.punish.noTemplates")}</p>
        ) : (
          <CheckedField
            name="template"
            label={t("punishments.punish.reason")}
            error={chosen?.running ? templateProblem : undefined}
          >
            {(control) => (
              <Select
                {...control}
                placeholder={t("punishments.punish.pick")}
                disabled={choices.isPending}
                options={templates.map((choice) => ({
                  value: choice.templateId,
                  label: choice.name,
                  hint: choice.running
                    ? t("punishments.punish.runs")
                    : t(`punishments.punish.gives.${choice.kind}`, {
                        length: lengthText(choice.durationSeconds),
                      }),
                }))}
                value={templateId}
                onValueChange={setTemplate}
              />
            )}
          </CheckedField>
        )
      ) : (
        <>
          <CheckedField name="kind" label={t("punishments.punish.kind")}>
            {(control) => (
              <Segmented
                {...control}
                label={t("punishments.punish.kind")}
                options={kinds.map((value) => ({
                  value,
                  label: t(`punishments.kind.${value}`),
                }))}
                value={kind}
                onValueChange={(next) => setOwn({ ...own, kind: next })}
              />
            )}
          </CheckedField>
          <CheckedField
            name="reason"
            label={t("punishments.punish.reason")}
            hint={t("punishments.punish.reasonHint")}
          >
            {(control) => (
              <Input
                {...control}
                value={own.reason}
                maxLength={punishmentCreateBodyCustomOneReasonMax}
                onChange={(event) =>
                  setOwn({ ...own, reason: event.target.value })
                }
              />
            )}
          </CheckedField>
          {kind === "KICK" ? null : (
            <CheckedField name="length" label={t("punishments.columns.length")}>
              {(control) => (
                <LengthInput
                  {...control}
                  label={t("punishments.columns.length")}
                  value={own.length}
                  onChange={(length) => setOwn({ ...own, length })}
                />
              )}
            </CheckedField>
          )}
        </>
      )}
      {sentence === undefined || chosen?.running ? null : (
        <p aria-live="polite" className="text-text-2">
          {inWords("confirm", sentence.kind, sentence.length)}{" "}
          {mode === "template" && chosen !== undefined
            ? t("punishments.punish.before", { count: chosen.step - 1 })
            : null}
        </p>
      )}
    </ActionDialog>
  );
}

function byTemplate(
  choice: PunishmentChoiceView | undefined,
): Sentence | undefined {
  return choice === undefined
    ? undefined
    : {
        kind: choice.kind,
        length: choice.durationSeconds ?? null,
        request: { templateId: choice.templateId },
      };
}

function byHand(
  kind: PunishmentKind | undefined,
  { reason, length }: Own,
): Sentence | undefined {
  if (kind === undefined) return undefined;
  if (kind !== "KICK" && !isLength(length)) return undefined;
  const lasting = kind === "KICK" ? null : length;
  return {
    kind,
    length: lasting,
    request: {
      custom: { kind, reason: reason.trim(), durationSeconds: lasting },
    },
  };
}

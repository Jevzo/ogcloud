import type { PunishmentStep } from "@ogcloud/api-client";
import { Button, FieldProblem } from "@ogcloud/ui";
import { Plus, X } from "lucide-react";
import { useId } from "react";
import { useTranslation } from "react-i18next";
import { useFieldContext, useFieldError } from "../../form.tsx";
import { DAY_SECONDS } from "../../timing.ts";
import { isLength, LengthInput } from "./length-input.tsx";

// The API's own bound (`PunishmentTemplate.MAX_STEPS`).
const MOST_STEPS = 20;

export const FIRST_STEP: PunishmentStep = { durationSeconds: DAY_SECONDS };

/** Whether every step has a length. */
export const areSteps = (steps: readonly PunishmentStep[]) =>
  steps.every(({ durationSeconds }) => isLength(durationSeconds ?? null));

/** How long it lasts the first time, the second and so on; whoever comes back after the last one gets it again. */
export function StepsField() {
  const { t } = useTranslation("web");
  const field = useFieldContext<PunishmentStep[]>();
  const error = useFieldError();
  const errorId = useId();
  const steps = field.state.value;
  const change = (at: number, durationSeconds: number | null) =>
    field.handleChange(
      steps.map((step, index) => (index === at ? { durationSeconds } : step)),
    );
  return (
    <div className="flex flex-col gap-3">
      <ol className="flex flex-col gap-2">
        {steps.map(({ durationSeconds = null }, index) => {
          const label = t("punishments.time", {
            count: index + 1,
            ordinal: true,
          });
          return (
            // Steps have no id of their own; each is what stands at its place.
            <li key={index} className="flex items-center gap-2">
              <span className="w-24 shrink-0 font-label">{label}</span>
              <LengthInput
                label={label}
                value={durationSeconds}
                onChange={(seconds) => change(index, seconds)}
                aria-invalid={
                  error !== undefined && !isLength(durationSeconds)
                    ? true
                    : undefined
                }
                aria-describedby={error === undefined ? undefined : errorId}
              />
              {steps.length === 1 ? null : (
                <Button
                  kind="ghost"
                  className="in-data-readonly:hidden"
                  icon={X}
                  iconOnly
                  onClick={() =>
                    field.handleChange(steps.filter((_, at) => at !== index))
                  }
                >
                  {t("moderation.templates.removeStep", { step: label })}
                </Button>
              )}
            </li>
          );
        })}
      </ol>
      {error === undefined ? null : (
        <FieldProblem id={errorId}>{error}</FieldProblem>
      )}
      {steps.length >= MOST_STEPS ? null : (
        <Button
          icon={Plus}
          className="self-start in-data-readonly:hidden"
          onClick={() =>
            field.handleChange([...steps, steps.at(-1) ?? FIRST_STEP])
          }
        >
          {t("moderation.templates.addStep")}
        </Button>
      )}
    </div>
  );
}

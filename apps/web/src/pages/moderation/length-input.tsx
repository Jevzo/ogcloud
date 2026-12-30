import { punishmentCreateBodyCustomOneDurationSecondsMax as LONGEST } from "@ogcloud/api-client/zod";
import { Input, Select } from "@ogcloud/ui";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { DAY_SECONDS, HOUR_SECONDS, MINUTE_SECONDS } from "../../timing.ts";

// The largest first: a stored length shows in the largest unit it is a whole number of.
const UNITS = {
  days: DAY_SECONDS,
  hours: HOUR_SECONDS,
  minutes: MINUTE_SECONDS,
  seconds: 1,
} as const;
type Unit = keyof typeof UNITS;
const UNIT_NAMES = Object.keys(UNITS) as Unit[];
const FOR_EVER = "forEver";

interface Written {
  amount: string;
  unit: Unit | typeof FOR_EVER;
}

const FIRST: Written = { amount: "1", unit: "days" };
const DIGITS = /^\d{0,7}$/;

/** The seconds somebody typed, null for ever, and NaN while no amount stands there. */
function secondsOf({ amount, unit }: Written): number | null {
  if (unit === FOR_EVER) return null;
  return amount === "" ? Number.NaN : Number(amount) * UNITS[unit];
}

function writtenAs(seconds: number | null): Written {
  if (seconds === null) return { amount: "", unit: FOR_EVER };
  if (Number.isNaN(seconds)) return { ...FIRST, amount: "" };
  const unit =
    UNIT_NAMES.find((name) => seconds % UNITS[name] === 0) ?? "seconds";
  return { amount: String(seconds / UNITS[unit]), unit };
}

/** Whether [seconds] is a length a punishment can have. */
export function isLength(seconds: number | null): boolean {
  return seconds === null || (seconds > 0 && seconds <= LONGEST);
}

interface LengthInputProps {
  id?: string;
  /** In seconds; null never ends, NaN is one still to be typed. */
  value: number | null;
  onChange: (seconds: number | null) => void;
  /** Names both parts for screen readers, such as "Second time". */
  label: string;
  "aria-describedby"?: string | undefined;
  "aria-invalid"?: true | undefined;
}

/** How long a mute or ban lasts: an amount and its unit, or for ever. */
export function LengthInput({
  id,
  value,
  onChange,
  label,
  ...state
}: LengthInputProps) {
  const { t } = useTranslation("web");
  const [typed, setTyped] = useState<Written | null>(null);
  // Whatever else sets the value, such as Discard, also replaces what was typed.
  const written =
    typed !== null && Object.is(secondsOf(typed), value)
      ? typed
      : writtenAs(value);
  const { amount, unit } = written;
  const change = (next: Written) => {
    setTyped(next);
    onChange(secondsOf(next));
  };
  return (
    <div className="flex gap-2">
      {unit === FOR_EVER ? null : (
        <Input
          {...state}
          id={id}
          className="w-24"
          inputMode="numeric"
          aria-label={t("punishments.length.amount", { label })}
          value={amount}
          onChange={(event) =>
            DIGITS.test(event.target.value)
              ? change({ amount: event.target.value, unit })
              : undefined
          }
        />
      )}
      <Select
        {...(unit === FOR_EVER ? { ...state, id } : {})}
        className="w-36"
        aria-label={t("punishments.length.unit", { label })}
        options={[
          // Seconds only where a length from elsewhere needs them.
          ...UNIT_NAMES.toReversed()
            .filter((name) => name !== "seconds" || unit === "seconds")
            .map((name) => ({
              value: name,
              label: t(`punishments.length.units.${name}`),
            })),
          { value: FOR_EVER, label: t("punishments.forEver") },
        ]}
        value={unit}
        onValueChange={(next) =>
          change(
            next === FOR_EVER
              ? { amount: "", unit: next }
              : {
                  amount: unit === FOR_EVER ? FIRST.amount : amount,
                  unit: next,
                },
          )
        }
      />
    </div>
  );
}

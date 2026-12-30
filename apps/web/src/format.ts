import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { GIB, MIB } from "./quantity.ts";
import {
  DAY_SECONDS,
  HOUR_SECONDS,
  MINUTE_SECONDS,
  SECOND_MS,
} from "./timing.ts";

/** Stands for a value that there is not; in a page of its own it is `<Unknown />`. */
export const NO_VALUE = "—";

const BYTE_UNITS = [
  "byte",
  "kilobyte",
  "megabyte",
  "gigabyte",
  "terabyte",
] as const;
const BYTE_STEP = 1_000;
const RELATIVE_UNITS: readonly [Intl.RelativeTimeFormatUnit, number][] = [
  ["day", DAY_SECONDS],
  ["hour", HOUR_SECONDS],
  ["minute", MINUTE_SECONDS],
  ["second", 1],
];

export interface Formats {
  number: (value: number) => string;
  /** A change, with its sign: "+212", "−40", "0". */
  signed: (value: number) => string;
  /** A large count, shortened: "2.8M". */
  compact: (value: number) => string;
  /** A share of one as "42%", rounded down so that only what is finished reads 100%. */
  percent: (share: number) => string;
  /** A size in the largest fitting unit: "812 kB", "1.4 GB". */
  bytes: (value: number) => string;
  /** Memory in the units a group's limit is set in: "612 MiB", "1.3 GiB". */
  memory: (bytes: number) => string;
  /** A measured value to one decimal, also a round one: "20.0". */
  tenths: (value: number) => string;
  /** A time of day, such as a chart's axis labels. */
  clock: (at: Date) => string;
  /** A date alone: "Nov 12, 2026". */
  date: (at: Date) => string;
  /** A date with its time: "Nov 12, 2026, 2:07 PM". */
  dateTime: (at: Date) => string;
  /** How long ago, in the largest whole unit: "4 minutes ago". */
  ago: (at: Date, now: number) => string;
  /** How long something has lasted since [at], in the largest whole unit: "4 days". */
  since: (at: Date, now: number) => string;
  /** A length in its two largest units: "7 days", "1 hour 30 minutes". */
  duration: (seconds: number) => string;
}

/** Number and time formats in the interface's language. */
export function useFormat(): Formats {
  const { i18n } = useTranslation();
  return useMemo(() => {
    const number = new Intl.NumberFormat(i18n.language);
    const signed = new Intl.NumberFormat(i18n.language, {
      signDisplay: "exceptZero",
    });
    const bytes = BYTE_UNITS.map(
      (unit) =>
        new Intl.NumberFormat(i18n.language, {
          style: "unit",
          unit,
          unitDisplay: "short",
          maximumFractionDigits: 1,
        }),
    );
    const tenths = new Intl.NumberFormat(i18n.language, {
      minimumFractionDigits: 1,
      maximumFractionDigits: 1,
    });
    const percent = new Intl.NumberFormat(i18n.language, {
      style: "percent",
      maximumFractionDigits: 0,
      roundingMode: "floor",
    });
    const clock = new Intl.DateTimeFormat(i18n.language, {
      hour: "numeric",
      minute: "2-digit",
    });
    const compact = new Intl.NumberFormat(i18n.language, {
      notation: "compact",
      maximumFractionDigits: 1,
    });
    const date = new Intl.DateTimeFormat(i18n.language, {
      dateStyle: "medium",
    });
    const dateTime = new Intl.DateTimeFormat(i18n.language, {
      dateStyle: "medium",
      timeStyle: "short",
    });
    const relative = new Intl.RelativeTimeFormat(i18n.language, {
      numeric: "auto",
    });
    const lengths = new Map(
      RELATIVE_UNITS.map(([unit]) => [
        unit,
        new Intl.NumberFormat(i18n.language, {
          style: "unit",
          unit,
          unitDisplay: "long",
        }),
      ]),
    );
    const length = (count: number, unit: Intl.RelativeTimeFormatUnit) =>
      lengths.get(unit)?.format(count) ?? String(count);
    const largest = (seconds: number) =>
      RELATIVE_UNITS.find(([, length]) => Math.abs(seconds) >= length) ?? [
        "second",
        1,
      ];
    return {
      number: (value) => number.format(value),
      signed: (value) => signed.format(value),
      compact: (value) => compact.format(value),
      bytes: (value) => {
        const step = Math.min(
          BYTE_UNITS.length - 1,
          Math.max(
            0,
            Math.floor(Math.log(Math.max(1, value)) / Math.log(BYTE_STEP)),
          ),
        );
        return bytes[step]?.format(value / BYTE_STEP ** step) ?? String(value);
      },
      memory: (value) =>
        value < GIB
          ? `${number.format(Math.round(value / MIB))} MiB`
          : `${tenths.format(value / GIB)} GiB`,
      tenths: (value) => tenths.format(value),
      percent: (share) => percent.format(share),
      clock: (at) => clock.format(at),
      date: (at) => date.format(at),
      dateTime: (at) => dateTime.format(at),
      ago: (at, now) => {
        const seconds = Math.round((at.getTime() - now) / SECOND_MS);
        const [unit, size] = largest(seconds);
        // Whole units that have passed, as `since` counts them.
        return relative.format(Math.trunc(seconds / size), unit);
      },
      since: (at, now) => {
        const seconds = Math.max(
          0,
          Math.round((now - at.getTime()) / SECOND_MS),
        );
        const [unit, size] = largest(seconds);
        return length(Math.floor(seconds / size), unit);
      },
      duration: (seconds) => {
        const parts = RELATIVE_UNITS.map(([unit, size], index) => {
          const [, larger = Number.POSITIVE_INFINITY] =
            RELATIVE_UNITS[index - 1] ?? [];
          return { unit, count: Math.floor((seconds % larger) / size) };
        }).filter(({ count }) => count > 0);
        return parts.length === 0
          ? length(0, "second")
          : parts
              .slice(0, 2)
              .map(({ unit, count }) => length(count, unit))
              .join(" ");
      },
    };
  }, [i18n.language]);
}

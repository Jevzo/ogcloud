import { addDays, addHours, setHours, setMinutes } from "date-fns";
import { CalendarDays, ChevronLeft, ChevronRight } from "lucide-react";
import { type ButtonHTMLAttributes, useId, useState } from "react";
import { DayPicker } from "react-day-picker";
import { useTranslation } from "react-i18next";
import { cn } from "../lib/cn.ts";
import { Button } from "./button.tsx";
import { controlFrame } from "./input.tsx";
import { Popover } from "./popover.tsx";

/** No end date: a permanent rank, for instance. */
export const PERMANENT = null;

const QUICK_PICKS = [
  { key: "hour", at: (now: Date, sign: number) => addHours(now, sign) },
  { key: "day", at: (now: Date, sign: number) => addDays(now, sign) },
  { key: "week", at: (now: Date, sign: number) => addDays(now, sign * 7) },
  { key: "month", at: (now: Date, sign: number) => addDays(now, sign * 30) },
] as const;

const HOURS_AND_MINUTES = /^(\d{1,2}):([0-5]\d)\s*([ap]m)?$/i;
const NOON = 12;
const DAY_HOURS = 24;

/** The hours and minutes of "19:40" and "7:40 PM" alike, whichever clock somebody writes. */
function clockOf(text: string): [hours: number, minutes: number] | null {
  const match = HOURS_AND_MINUTES.exec(text.trim());
  if (match === null) return null;
  const [hours, minutes] = [Number(match[1]), Number(match[2])];
  const half = match[3]?.toLowerCase();
  if (half === undefined) return hours < DAY_HOURS ? [hours, minutes] : null;
  if (hours < 1 || hours > NOON) return null;
  return [(hours % NOON) + (half === "pm" ? NOON : 0), minutes];
}

// Written both ways it is unmistakable which clock an example follows.
const EXAMPLE = new Date(2026, 0, 1, 19, 40);

interface DateTimePickerProps {
  id?: string;
  value: Date | null;
  onChange: (value: Date | null) => void;
  /** Quick picks count from here; injected so pages and tests share one clock (AGENTS.md §10). */
  now: Date;
  /** Offers the times behind `now`, as a log's filter needs, instead of those ahead of it. */
  past?: boolean;
  allowPermanent?: boolean;
  /** Shown while no time is picked and permanence is not offered, e.g. "Any time" in a filter. */
  placeholder?: string;
  className?: string;
  "aria-label"?: string | undefined;
  "aria-describedby"?: string | undefined;
  "aria-invalid"?: true | undefined;
}

/** A date and time with quick picks; changes apply only when confirmed. */
export function DateTimePicker({
  value,
  onChange,
  now,
  past = false,
  allowPermanent = false,
  placeholder,
  className,
  "aria-describedby": describedBy,
  ...trigger
}: DateTimePickerProps) {
  const { t, i18n } = useTranslation("ui");
  const [open, setOpen] = useState(false);
  const [draft, setDraft] = useState<Date | null>(value);
  const [time, setTime] = useState(formatTime(value ?? now, i18n.language));
  const format = new Intl.DateTimeFormat(i18n.language, {
    dateStyle: "medium",
    timeStyle: "short",
  });
  // The calendar's own words come from date-fns in English; these follow the catalog's language.
  const written = (options: Intl.DateTimeFormatOptions) =>
    new Intl.DateTimeFormat(i18n.language, options);
  const fullDay = written({ dateStyle: "full" });
  const monthOf = (date: Date) =>
    written({ month: "long", year: "numeric" }).format(date);
  const weekdayOf = (date: Date) => written({ weekday: "short" }).format(date);
  // A label replaces the button's own text for screen readers, so the chosen time describes it.
  const chosenId = useId();

  const openWith = (next: boolean) => {
    if (next) {
      setDraft(value);
      setTime(formatTime(value ?? now, i18n.language));
    }
    setOpen(next);
  };
  const pick = (date: Date | null) => {
    setDraft(date);
    if (date !== null) setTime(formatTime(date, i18n.language));
  };
  const clock = clockOf(time);
  const withTime = (date: Date): Date =>
    clock === null ? date : setMinutes(setHours(date, clock[0]), clock[1]);
  const chosen = draft === null ? null : withTime(draft);
  const problem =
    chosen === null
      ? undefined
      : clock === null
        ? t("date.unreadable", {
            example: formatTime(EXAMPLE, i18n.language),
          })
        : !past && chosen <= now
          ? t("date.over")
          : past && chosen > now
            ? t("date.ahead")
            : undefined;
  const problemId = useId();

  return (
    <Popover
      open={open}
      onOpenChange={openWith}
      label={trigger["aria-label"] ?? t("date.none")}
      className="flex overflow-hidden"
      trigger={
        <button
          type="button"
          data-skeleton=""
          aria-expanded={open}
          {...trigger}
          aria-describedby={cn(chosenId, describedBy)}
          className={cn(
            controlFrame,
            "flex h-control w-full cursor-pointer items-center gap-2 px-2.5 text-left outline-none focus-visible:border-accent focus-visible:ring-3 focus-visible:ring-accent/30 aria-expanded:border-accent aria-expanded:ring-3 aria-expanded:ring-accent/30",
            className,
          )}
        >
          <CalendarDays
            aria-hidden="true"
            size={16}
            strokeWidth={1.75}
            className="text-text-2"
          />
          <span id={chosenId} className="flex-1 truncate tabular-nums">
            {value === null
              ? allowPermanent
                ? t("date.permanent")
                : (placeholder ?? t("date.none"))
              : format.format(value)}
          </span>
        </button>
      }
    >
      <div className="flex w-32 flex-col gap-0.5 border-border-subtle border-r p-2">
        {QUICK_PICKS.map((quick) => {
          const at = quick.at(now, past ? -1 : 1);
          return (
            <QuickPick
              key={quick.key}
              active={draft?.getTime() === at.getTime()}
              onPress={() => pick(at)}
            >
              {t(`date.${past ? "ago" : "quick"}.${quick.key}`)}
            </QuickPick>
          );
        })}
        {allowPermanent ? (
          <QuickPick active={draft === null} onPress={() => pick(PERMANENT)}>
            {t("date.permanent")}
          </QuickPick>
        ) : null}
      </div>
      <div className="flex flex-col p-3">
        <DayPicker
          mode="single"
          required={false}
          selected={draft ?? undefined}
          onSelect={(date) => pick(date === undefined ? null : withTime(date))}
          defaultMonth={draft ?? now}
          disabled={past ? { after: now } : { before: now }}
          weekStartsOn={1}
          today={now}
          components={{
            PreviousMonthButton: PreviousMonth,
            NextMonthButton: NextMonth,
          }}
          formatters={{ formatCaption: monthOf, formatWeekdayName: weekdayOf }}
          labels={{
            labelNav: () => t("date.months"),
            labelGrid: monthOf,
            labelWeekday: weekdayOf,
            labelDayButton: (date, { today, selected }) =>
              [
                today && t("date.today"),
                fullDay.format(date),
                selected && t("date.selected"),
              ]
                .filter(Boolean)
                .join(", "),
          }}
          classNames={{
            root: "relative",
            months: "flex",
            month: "flex flex-col gap-2",
            month_caption: "flex h-button-sm items-center",
            caption_label: "font-bold",
            nav: "absolute top-0 right-0 flex gap-0.5",
            month_grid: "border-separate border-spacing-0.5",
            weekday: "h-6 w-8.5 font-normal text-meta text-text-3",
            day: "p-0",
            day_button:
              "grid h-7.5 w-8.5 cursor-pointer place-items-center rounded-control text-small tabular-nums hover:bg-surface-3",
            today:
              "font-bold [&>button]:shadow-[inset_0_0_0_1px_var(--og-border-control)]",
            selected:
              "[&>button]:bg-accent [&>button]:font-bold [&>button]:text-on-accent",
            outside: "text-text-disabled",
            disabled:
              "text-text-disabled [&>button]:cursor-not-allowed [&>button]:hover:bg-transparent",
          }}
        />
        <div className="mt-2.5 flex items-center gap-2 border-border-subtle border-t pt-2.5">
          <label className="flex items-center gap-2 text-small text-text-2">
            {t("date.time")}
            <input
              value={time}
              aria-invalid={problem === undefined ? undefined : true}
              aria-describedby={problem === undefined ? undefined : problemId}
              onChange={(event) => setTime(event.target.value)}
              className={cn(
                controlFrame,
                "h-button-sm w-22 px-2 text-small tabular-nums outline-none",
              )}
            />
          </label>
          <span className="flex-1" />
          <Button kind="ghost" size="sm" onClick={() => setOpen(false)}>
            {t("actions.cancel")}
          </Button>
          <Button
            kind="primary"
            size="sm"
            disabled={problem !== undefined}
            onClick={() => {
              onChange(chosen);
              setOpen(false);
            }}
          >
            {t("actions.apply")}
          </Button>
        </div>
        {problem === undefined ? null : (
          <p
            id={problemId}
            role="alert"
            className="max-w-64 pt-2 text-danger text-small"
          >
            {problem}
          </p>
        )}
      </div>
    </Popover>
  );
}

function QuickPick({
  active,
  onPress,
  children,
}: {
  active: boolean;
  onPress: () => void;
  children: string;
}) {
  return (
    <Button
      kind="ghost"
      size="sm"
      aria-pressed={active}
      onClick={onPress}
      className={cn(
        "justify-start",
        active
          ? "bg-accent-soft text-accent hover:bg-accent-soft"
          : "font-normal",
      )}
    >
      {children}
    </Button>
  );
}

type MonthButtonProps = Pick<
  ButtonHTMLAttributes<HTMLButtonElement>,
  "onClick" | "aria-disabled"
>;

function PreviousMonth(props: MonthButtonProps) {
  return <MonthButton {...props} direction="previousMonth" />;
}

function NextMonth(props: MonthButtonProps) {
  return <MonthButton {...props} direction="nextMonth" />;
}

function MonthButton({
  direction,
  onClick,
  "aria-disabled": disabled,
}: MonthButtonProps & { direction: "previousMonth" | "nextMonth" }) {
  const { t } = useTranslation("ui");
  return (
    <Button
      kind="ghost"
      size="sm"
      icon={direction === "nextMonth" ? ChevronRight : ChevronLeft}
      iconOnly
      disabled={disabled === true}
      onClick={onClick}
    >
      {t(`date.${direction}`)}
    </Button>
  );
}

/** The time as the button and the pages write it, "7:40 PM" in English. */
function formatTime(date: Date, language: string): string {
  return new Intl.DateTimeFormat(language, { timeStyle: "short" }).format(date);
}

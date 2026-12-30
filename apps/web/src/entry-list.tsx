import {
  Button,
  CheckedField,
  CheckedFields,
  cn,
  Input,
  useCheck,
} from "@ogcloud/ui";
import { useStore } from "@tanstack/react-form";
import type { TFunction } from "i18next";
import { ChevronDown, ChevronUp, Plus, X } from "lucide-react";
import { type KeyboardEvent, useRef, useState } from "react";
import { flushSync } from "react-dom";
import { useTranslation } from "react-i18next";
import { useFieldContext, useFieldError } from "./form.tsx";

/** [entries] with those of [more] it lacks; one that differs only in its capitals is the same. */
function joined(entries: readonly string[], more: readonly string[]): string[] {
  const all = new Map<string, string>();
  for (const entry of [...entries, ...more]) {
    const key = entry.toLowerCase();
    if (!all.has(key)) all.set(key, entry);
  }
  return [...all.values()];
}

const same = (a: readonly string[], b: readonly string[]) =>
  a.length === b.length && a.every((entry, index) => entry === b[index]);

/** The entries of a text that holds one a line. */
export const linesIn = (text: string): string[] =>
  text
    .split("\n")
    .map((line) => line.trim().replaceAll(/\s+/g, " "))
    .filter((line) => line !== "");

const SHOWN_LETTERS = 20;

/** Why the API would refuse this many entries, or entries this long. */
export function listProblem(
  entries: readonly string[],
  { longest, most }: { longest: number; most: number },
  t: TFunction<"web">,
): string | undefined {
  const long = entries.find((entry) => entry.length > longest);
  if (long !== undefined)
    return t("forms.entryLong", {
      entry: `${long.slice(0, SHOWN_LETTERS)}…`,
      limit: longest,
    });
  return entries.length > most
    ? t("forms.entriesMany", { limit: most })
    : undefined;
}

interface EntryListProps {
  /** What the list holds, where no card says it. */
  title?: string;
  /** What one entry is; it stands above the add row. */
  label: string;
  hint: string;
  /** What it means that there is none. */
  none: string;
  placeholder?: string;
  mono?: boolean;
  /** Their order counts: one below the other, with buttons to move them. */
  ordered?: boolean;
  /** The entries in what was typed or pasted, however they are parted in it. */
  read: (text: string) => string[];
  /** An entry as it is shown, such as a command with its slash. */
  shown?: (entry: string) => string;
}

interface AddRow {
  typed: string;
  kept: readonly string[];
  /** The value made of the two above. */
  written: readonly string[];
  /** How often the form had been sent. */
  sent: number;
}

/**
 * A form's list of short texts, each in a box of its own to take out, with a row to add more. What stands in the add
 * row is part of the value at once, so whoever saves without pressing Add has added it too.
 */
function EntryList({
  title,
  label,
  hint,
  none,
  ordered = false,
  read,
  shown = (entry) => entry,
  value,
  onChange,
  ...input
}: EntryListProps & {
  value: readonly string[];
  onChange: (value: string[]) => void;
}) {
  const { t } = useTranslation("web");
  const field = useFieldContext<unknown>();
  const error = useFieldError();
  const sent = useStore(field.form.store, (state) => state.submissionAttempts);
  const [row, setRow] = useState<AddRow>();
  const list = useRef<HTMLUListElement>(null);
  // A save, or whatever else sets the value, such as Discard, takes what was typed in or away.
  const typing =
    row?.sent === sent && same(row.written, value) ? row : undefined;
  const { typed, kept } = typing ?? { typed: "", kept: value };
  const fresh = joined(kept, read(typed)).slice(kept.length);

  const change = (next: Partial<Pick<AddRow, "typed" | "kept">>) => {
    const changed = { typed, kept, ...next };
    const written = joined(changed.kept, read(changed.typed));
    setRow({ ...changed, written, sent });
    onChange(written);
  };
  const add = (entries: readonly string[]) =>
    change({ typed: "", kept: joined(kept, entries) });

  const [first] = read(typed);
  const twice =
    first === undefined
      ? t("forms.required")
      : t("lists.twice", { entry: shown(first) });
  const check = useCheck({ entry: fresh.length === 0 ? twice : error }, () => {
    add(fresh);
    // On to the next one.
    check.fields.current?.querySelector("input")?.focus();
  });
  // Enter adds too; the list sits inside the page's form, so it must not submit it.
  const onEnter = (event: KeyboardEvent) => {
    if (event.key !== "Enter") return;
    event.preventDefault();
    check.submit();
  };
  const move = (from: number, by: -1 | 1) => {
    const next = kept.filter((_, at) => at !== from);
    next.splice(from + by, 0, ...kept.slice(from, from + 1));
    // The same button of the moved entry keeps the focus, or the other one at an end, where that is gone.
    flushSync(() => change({ kept: next }));
    const buttons = list.current?.children
      .item(from + by)
      ?.querySelectorAll<HTMLElement>("button:not(.invisible)");
    (buttons?.[by === 1 && buttons.length > 2 ? 1 : 0] ?? null)?.focus();
  };

  return (
    <div className="flex flex-col gap-3">
      {title === undefined ? null : <span className="font-label">{title}</span>}
      {kept.length === 0 ? (
        <p className="text-small text-text-3">{none}</p>
      ) : (
        <ul
          ref={list}
          aria-label={title ?? label}
          className={cn(
            // Room for the focus rings, which the box would cut off.
            "-m-1 grid max-h-rows gap-2 overflow-y-auto p-1",
            ordered
              ? "grid-cols-1"
              : "grid-cols-[repeat(auto-fill,minmax(min(--spacing(64),100%),1fr))]",
          )}
        >
          {kept.map((entry, at) => (
            <li
              key={entry}
              data-skeleton=""
              className="flex h-control min-w-0 items-center rounded-control border border-border bg-surface-2 pl-2.5 in-data-readonly:pr-2.5"
            >
              <span
                title={shown(entry)}
                className={cn(
                  "min-w-0 flex-1 truncate",
                  input.mono === true && "font-mono text-mono",
                )}
              >
                {shown(entry)}
              </span>
              {ordered ? (
                <>
                  <Button
                    kind="ghost"
                    size="sm"
                    icon={ChevronUp}
                    iconOnly
                    className={cn(
                      "in-data-readonly:hidden",
                      at === 0 && "invisible",
                    )}
                    onClick={() => move(at, -1)}
                  >
                    {t("lists.up", { entry: shown(entry) })}
                  </Button>
                  <Button
                    kind="ghost"
                    size="sm"
                    icon={ChevronDown}
                    iconOnly
                    className={cn(
                      "in-data-readonly:hidden",
                      at === kept.length - 1 && "invisible",
                    )}
                    onClick={() => move(at, 1)}
                  >
                    {t("lists.down", { entry: shown(entry) })}
                  </Button>
                </>
              ) : null}
              <Button
                kind="ghost"
                size="sm"
                icon={X}
                iconOnly
                className="in-data-readonly:hidden"
                onClick={() =>
                  change({ kept: kept.filter((other) => other !== entry) })
                }
              >
                {t("lists.remove", { entry: shown(entry) })}
              </Button>
            </li>
          ))}
        </ul>
      )}
      <div className="border-border-subtle border-t pt-3 in-data-readonly:hidden">
        <CheckedFields check={check}>
          <CheckedField name="entry" label={label} hint={hint} error={error}>
            {(control) => (
              <div className="flex gap-2">
                <Input
                  {...control}
                  {...input}
                  className="min-w-0 flex-1"
                  spellCheck={false}
                  value={typed}
                  onChange={(event) => {
                    check.reset();
                    change({ typed: event.target.value });
                  }}
                  onKeyDown={onEnter}
                  onPaste={(event) => {
                    // An input would run the lines of a list into one.
                    const entries = read(event.clipboardData.getData("text"));
                    if (entries.length < 2) return;
                    event.preventDefault();
                    add([...fresh, ...entries]);
                  }}
                  onBlur={field.handleBlur}
                />
                <Button icon={Plus} onClick={check.submit}>
                  {t("lists.add")}
                </Button>
              </div>
            )}
          </CheckedField>
        </CheckedFields>
      </div>
    </div>
  );
}

/** A field that holds a list of texts. */
export function ListField(props: EntryListProps) {
  const field = useFieldContext<string[]>();
  return (
    <EntryList
      {...props}
      value={field.state.value}
      onChange={field.handleChange}
    />
  );
}

/** A field whose list is one text, its entries parted by spaces. */
export function SpacedListField(props: Omit<EntryListProps, "read">) {
  const field = useFieldContext<string>();
  return (
    <EntryList
      {...props}
      read={wordsIn}
      value={wordsIn(field.state.value)}
      onChange={(entries) => field.handleChange(entries.join(" "))}
    />
  );
}

const wordsIn = (text: string): string[] =>
  text.split(/\s+/).filter((word) => word !== "");

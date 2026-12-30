import { Command } from "cmdk";
import { Check, ChevronDown } from "lucide-react";
import { type ReactNode, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { cn } from "../lib/cn.ts";
import { controlTrigger } from "./input.tsx";
import { optionRow, Popover } from "./popover.tsx";
import { ListNote, type SelectOption } from "./select.tsx";

/** A choice of a combobox, whose rows may be taller. */
export interface ComboboxOption<T extends string> extends SelectOption<T> {
  /** A sentence below the label on what is chosen with it. */
  detail?: string;
}

interface OptionListProps<T extends string> {
  options: readonly ComboboxOption<T>[];
  selected: T | undefined;
  onPick: (value: T) => void;
  onType: (typed: string) => void;
  mono: boolean;
  allowOther: boolean;
  empty: ReactNode;
}

/** Whether an option holds what was typed; cmdk's own matching also finds its letters scattered through a name. */
function holds(value: string, search: string, keywords: string[] = []): number {
  const typed = search.trim().toLowerCase();
  return [value, ...keywords].some((text) => text.toLowerCase().includes(typed))
    ? 1
    : 0;
}

function OptionList<T extends string>({
  options,
  selected,
  onPick,
  onType,
  mono,
  allowOther,
  empty,
}: OptionListProps<T>) {
  const { t } = useTranslation("ui");
  const [search, setSearch] = useState("");
  const typed = search.trim();
  const other =
    allowOther && typed !== "" && options.every(({ value }) => value !== typed);
  return (
    <Command className="flex flex-col" filter={holds} loop>
      <Command.Input
        placeholder={t(allowOther ? "list.searchOrType" : "list.search")}
        value={search}
        onValueChange={(next) => {
          setSearch(next);
          onType(next.trim());
        }}
        className="h-control border-border-subtle border-b bg-transparent px-3 outline-none placeholder:text-text-3"
      />
      <Command.List className="max-h-72 overflow-y-auto p-1">
        <Command.Empty>
          <ListNote>
            {options.length === 0 && typed === ""
              ? (empty ?? t("list.empty"))
              : t("list.noResults")}
          </ListNote>
        </Command.Empty>
        {options.map((option) => {
          const current = option.value === selected;
          return (
            <Command.Item
              key={option.value}
              value={option.value}
              keywords={[option.label, option.detail ?? ""]}
              onSelect={() => onPick(option.value)}
              className={cn(
                optionRow,
                option.detail !== undefined && "h-auto py-1.5",
              )}
            >
              <span className="flex min-w-0 flex-1 flex-col">
                <span
                  className={cn(
                    "truncate",
                    mono && "font-mono text-mono",
                    current && "font-label text-accent",
                  )}
                >
                  {option.label}
                </span>
                {option.detail === undefined ? null : (
                  <span className="text-meta text-text-3">{option.detail}</span>
                )}
              </span>
              <span className="max-w-3/5 truncate text-meta text-text-3">
                {option.hint}
              </span>
              <span className="grid w-4 place-items-center">
                {current ? (
                  <Check
                    aria-hidden="true"
                    size={15}
                    strokeWidth={2.25}
                    className="text-accent"
                  />
                ) : null}
              </span>
            </Command.Item>
          );
        })}
        {other ? (
          <Command.Item
            value={typed}
            onSelect={() => onPick(typed as T)}
            className={optionRow}
          >
            <span className="flex-1 truncate">
              {t("list.useTyped", { typed })}
            </span>
          </Command.Item>
        ) : null}
      </Command.List>
    </Command>
  );
}

interface ComboboxProps<T extends string> {
  id?: string;
  options: readonly ComboboxOption<T>[];
  value: T | undefined;
  onValueChange: (value: T) => void;
  placeholder: string;
  mono?: boolean;
  /** Takes what was typed as well, where the options are only suggestions; leaving the list keeps it, Escape does not. */
  allowOther?: boolean;
  /** Why there is nothing to choose, such as a list still loading. */
  empty?: ReactNode;
  /** Its name where no label stands above it, as in a filter bar. */
  "aria-label"?: string;
  "aria-describedby"?: string | undefined;
  "aria-invalid"?: true | undefined;
}

/** One value from a long or searchable list. */
export function Combobox<T extends string>({
  options,
  value,
  onValueChange,
  placeholder,
  mono = false,
  allowOther = false,
  empty,
  ...trigger
}: ComboboxProps<T>) {
  const [open, setOpen] = useState(false);
  const typed = useRef("");
  // A value of one's own, or one whose option is gone, still shows.
  const shown =
    options.find((option) => option.value === value)?.label ?? (value || null);
  return (
    <Popover
      open={open}
      onOpenChange={(next) => {
        typed.current = "";
        setOpen(next);
      }}
      onLeave={() => {
        if (allowOther && typed.current !== "")
          onValueChange(typed.current as T);
      }}
      className={cn(
        "w-(--radix-popover-trigger-width)",
        options.some((option) => option.detail !== undefined)
          ? "min-w-96"
          : "min-w-64",
      )}
      trigger={
        <button
          type="button"
          role="combobox"
          data-skeleton=""
          aria-expanded={open}
          {...trigger}
          className={controlTrigger}
        >
          <span
            className={cn(
              "flex-1 truncate",
              shown === null && "text-text-3",
              mono && "font-mono text-mono",
            )}
          >
            {shown ?? placeholder}
          </span>
          <ChevronDown aria-hidden="true" size={16} className="text-text-2" />
        </button>
      }
    >
      <OptionList
        options={options}
        selected={value}
        onPick={(option) => {
          // What was typed only looked for it.
          typed.current = "";
          onValueChange(option);
          setOpen(false);
        }}
        onType={(next) => {
          typed.current = next;
        }}
        mono={mono}
        allowOther={allowOther}
        empty={empty}
      />
    </Popover>
  );
}

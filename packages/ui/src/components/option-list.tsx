import { Command } from "cmdk";
import { Check, ChevronDown } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import { cn } from "../lib/cn.ts";
import { controlFrame } from "./input.tsx";
import { Popover } from "./popover.tsx";

export interface ListOption<T extends string> {
  value: T;
  label: string;
  hint?: ReactNode;
}

interface OptionListProps<T extends string> {
  options: readonly ListOption<T>[];
  selected: T | undefined;
  onPick: (value: T) => void;
  mono: boolean;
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
  mono,
}: OptionListProps<T>) {
  const { t } = useTranslation("ui");
  return (
    <Command className="flex flex-col" filter={holds} loop>
      <Command.Input
        placeholder={t("list.search")}
        className="h-control border-border-subtle border-b bg-transparent px-3 outline-none placeholder:text-text-3"
      />
      <Command.List className="max-h-72 overflow-y-auto p-1">
        <Command.Empty className="px-2 py-3 text-center text-small text-text-3">
          {t("list.noResults")}
        </Command.Empty>
        {options.map((option) => {
          const current = option.value === selected;
          return (
            <Command.Item
              key={option.value}
              value={option.value}
              keywords={[option.label]}
              onSelect={() => onPick(option.value)}
              className="flex h-row cursor-pointer select-none items-center gap-2.5 rounded-[calc(var(--radius-popover)-8px)] px-2 data-[selected=true]:bg-surface-3"
            >
              <span
                className={cn(
                  "flex-1 truncate",
                  mono && "font-mono text-mono",
                  current && "font-label text-accent",
                )}
              >
                {option.label}
              </span>
              <span className="text-meta text-text-3">{option.hint}</span>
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
      </Command.List>
    </Command>
  );
}

interface ComboboxProps<T extends string> {
  id?: string;
  options: readonly ListOption<T>[];
  value: T | undefined;
  onValueChange: (value: T) => void;
  placeholder: string;
  mono?: boolean;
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
  ...trigger
}: ComboboxProps<T>) {
  const [open, setOpen] = useState(false);
  const current = options.find((option) => option.value === value);
  return (
    <Popover
      open={open}
      onOpenChange={setOpen}
      className="w-(--radix-popover-trigger-width) min-w-64"
      trigger={
        <button
          type="button"
          role="combobox"
          data-skeleton=""
          aria-expanded={open}
          {...trigger}
          className={cn(
            controlFrame,
            "flex h-control w-full cursor-pointer items-center gap-2 px-2.5 text-left outline-none focus-visible:border-accent focus-visible:ring-3 focus-visible:ring-accent/30 aria-expanded:border-accent aria-expanded:ring-3 aria-expanded:ring-accent/30",
          )}
        >
          <span
            className={cn(
              "flex-1 truncate",
              current === undefined && "text-text-3",
              mono && "font-mono text-mono",
            )}
          >
            {current?.label ?? placeholder}
          </span>
          <ChevronDown aria-hidden="true" size={16} className="text-text-2" />
        </button>
      }
    >
      <OptionList
        options={options}
        selected={value}
        onPick={(option) => {
          onValueChange(option);
          setOpen(false);
        }}
        mono={mono}
      />
    </Popover>
  );
}

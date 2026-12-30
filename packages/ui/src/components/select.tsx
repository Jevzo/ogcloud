import { Check, ChevronDown } from "lucide-react";
import { Select as Primitive } from "radix-ui";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { cn } from "../lib/cn.ts";
import { useNonce } from "../nonce.ts";
import { controlTrigger } from "./input.tsx";
import { optionRow, popoverSurface } from "./popover.tsx";

/** One choice of a select or a combobox. */
export interface SelectOption<T extends string> {
  value: T;
  label: string;
  /** Muted text after the label, e.g. a group's type. */
  hint?: ReactNode;
}

/** What a list of options says where it has none. */
export function ListNote({ children }: { children: ReactNode }) {
  return (
    <p className="max-w-64 px-2 py-3 text-center text-small text-text-3">
      {children}
    </p>
  );
}

interface SelectProps<T extends string> {
  id?: string;
  options: readonly SelectOption<T>[];
  value: T | undefined;
  onValueChange: (value: T) => void;
  placeholder?: string | undefined;
  /** Why there is nothing to choose, such as a list still loading. */
  empty?: ReactNode;
  disabled?: boolean;
  className?: string;
  "aria-describedby"?: string | undefined;
  "aria-invalid"?: true | undefined;
  /** For a select without a visible label, such as a list's filter. */
  "aria-label"?: string | undefined;
}

/** A closed list of a few options; longer or searchable lists use Combobox. */
export function Select<T extends string>({
  options,
  value,
  onValueChange,
  placeholder,
  empty,
  className,
  ...trigger
}: SelectProps<T>) {
  const { t } = useTranslation("ui");
  // Radix hides the viewport's scrollbar with a <style> of its own, which the CSP admits by nonce (D-0219).
  const nonce = useNonce();
  return (
    <Primitive.Root
      // Radix shows the placeholder for "", while undefined would hand the value over to Radix itself.
      value={value ?? ""}
      onValueChange={(next) => onValueChange(next as T)}
    >
      <Primitive.Trigger
        data-skeleton=""
        {...trigger}
        className={cn(
          controlTrigger,
          "data-placeholder:text-text-3",
          className,
        )}
      >
        <span className="flex-1 truncate">
          <Primitive.Value placeholder={placeholder} />
        </span>
        <Primitive.Icon>
          <ChevronDown aria-hidden="true" size={16} className="text-text-2" />
        </Primitive.Icon>
      </Primitive.Trigger>
      <Primitive.Portal>
        <Primitive.Content
          position="popper"
          sideOffset={6}
          className={cn(
            popoverSurface,
            "max-h-(--radix-select-content-available-height) min-w-(--radix-select-trigger-width) p-1",
          )}
        >
          <Primitive.Viewport nonce={nonce}>
            {options.length === 0 ? (
              <ListNote>{empty ?? t("list.empty")}</ListNote>
            ) : null}
            {options.map((option) => (
              <Primitive.Item
                key={option.value}
                value={option.value}
                className={cn(
                  optionRow,
                  "data-[state=checked]:font-label data-[state=checked]:text-accent",
                )}
              >
                <Primitive.ItemText>{option.label}</Primitive.ItemText>
                <span className="flex-1 text-right text-meta text-text-3">
                  {option.hint}
                </span>
                <span className="grid w-4 place-items-center">
                  <Primitive.ItemIndicator>
                    <Check aria-hidden="true" size={15} strokeWidth={2.25} />
                  </Primitive.ItemIndicator>
                </span>
              </Primitive.Item>
            ))}
          </Primitive.Viewport>
        </Primitive.Content>
      </Primitive.Portal>
    </Primitive.Root>
  );
}

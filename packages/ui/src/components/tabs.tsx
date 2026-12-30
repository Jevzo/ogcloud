import { Tabs as Primitive } from "radix-ui";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";

export interface Tab<T extends string> {
  value: T;
  label: string;
  content: ReactNode;
  /** Holds edits that are not saved yet, which its label then says while another tab shows. */
  changed?: boolean;
  /** Stays mounted, hidden, while another tab shows: e.g. a form whose leave guard must keep watching its edits. */
  keepMounted?: boolean;
}

interface TabsProps<T extends string> {
  label: string;
  tabs: readonly Tab<T>[];
  value: T;
  onValueChange: (value: T) => void;
}

/** Sections of one page that are worked on separately, such as a group's settings and its templates. */
export function Tabs<T extends string>({
  label,
  tabs,
  value,
  onValueChange,
}: TabsProps<T>) {
  const { t } = useTranslation("ui");
  return (
    <Primitive.Root
      // A column, so a long list inside may shrink to what the page has left.
      className="flex min-h-0 flex-col"
      value={value}
      onValueChange={(next) => onValueChange(next as T)}
    >
      <Primitive.List
        aria-label={label}
        className="mb-4 flex shrink-0 gap-1 border-border border-b"
      >
        {tabs.map((tab) => (
          <Primitive.Trigger
            key={tab.value}
            value={tab.value}
            className="-mb-px cursor-pointer border-transparent border-b-2 px-3 pb-2 rounded-control font-label text-text-2 hover:text-text data-[state=active]:border-accent data-[state=active]:text-text"
          >
            {tab.label}
            {tab.changed === true ? (
              <>
                <span
                  aria-hidden="true"
                  className="ml-1.5 inline-block size-1.5 rounded-full bg-accent align-middle"
                />
                <span className="sr-only">{t("tabs.changed")}</span>
              </>
            ) : null}
          </Primitive.Trigger>
        ))}
      </Primitive.List>
      {tabs.map((tab) => (
        <Primitive.Content
          key={tab.value}
          value={tab.value}
          {...(tab.keepMounted === true ? { forceMount: true } : {})}
          // No stop of its own: Radix makes one of it, and what it holds has its own.
          tabIndex={undefined}
          className="flex min-h-0 flex-col data-[state=inactive]:hidden"
        >
          {tab.content}
        </Primitive.Content>
      ))}
    </Primitive.Root>
  );
}

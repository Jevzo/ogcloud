import {
  Button,
  Drawer,
  inlineItems,
  type MenuGroup,
  type MenuItem,
} from "@ogcloud/ui";
import { type RegisteredRouter, useNavigate } from "@tanstack/react-router";
import { ArrowUpRight } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import { Details } from "./details.tsx";
import { useHeld } from "./held.ts";

type Routes = RegisteredRouter["routesByPath"];

/** Where a single record stands: a route with a parameter, and what fills that. */
export type RecordPage = {
  [Path in keyof Routes]: Path extends `${string}$${string}`
    ? { to: Path; params: Routes[Path]["types"]["allParams"] }
    : never;
}[keyof Routes];

/** The way to a record's own page, first in its row's menu and last in its drawer. */
export function usePageItem(label?: string): (page: RecordPage) => MenuItem {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  return (page) => ({
    label: label ?? t("actions.openPage"),
    icon: ArrowUpRight,
    onSelect: () => void navigate(page),
  });
}

/**
 * Which of a list's records its drawer shows, kept by its id: the drawer follows the list's refreshes and slides out,
 * still showing the record, once that is closed or gone. One that comes back does not open it again.
 */
export function useOpened<T>(
  records: readonly T[],
  idOf: (record: T) => string,
): {
  record: T | null;
  open: boolean;
  show: (record: T) => void;
  close: () => void;
} {
  const [id, setId] = useState<string | null>(null);
  const current = records.find((record) => idOf(record) === id) ?? null;
  if (id !== null && current === null) setId(null);
  return {
    record: useHeld(current),
    open: current !== null,
    show: (record) => setId(idOf(record)),
    close: () => setId(null),
  };
}

/** What a drawer shows of its record. */
export interface DrawerContent {
  title: ReactNode;
  /** The ones its page has beside the title. */
  badges?: ReactNode;
  /** What the record looks like, above its facts. */
  picture?: ReactNode;
  /** Detail rows: the list's columns in their order, then what the list has no room for. */
  facts: ReactNode;
  /** What belongs to it below its facts, such as what a change carried. */
  more?: ReactNode;
}

interface RecordDrawerProps extends DrawerContent {
  /** False slides the drawer out, still showing its record. */
  open: boolean;
  onClose: () => void;
  /** The row's menu, whose `inline` entries are the drawer's buttons in the same order. */
  actions?: readonly MenuGroup[] | undefined;
  /** The primary button: the record's own page, which stays its editor (D-0210). */
  openPage?: MenuItem | undefined;
}

/** A list row's record beside the list: its key facts, its everyday actions and the way to its page (D-0231). */
export function RecordDrawer({
  open,
  onClose,
  title,
  badges,
  picture,
  facts,
  more,
  actions = [],
  openPage,
}: RecordDrawerProps) {
  const inline = inlineItems(actions);
  return (
    <Drawer
      open={open}
      onOpenChange={(next) => (next ? undefined : onClose())}
      title={title}
      badges={badges}
      footer={
        inline.length === 0 && openPage === undefined ? undefined : (
          <>
            {inline.map(({ label, icon, onSelect }) => (
              <Button
                key={label}
                icon={icon}
                onClick={() => {
                  // One that is under way keeps the drawer; one that opened a dialog makes room for it.
                  const answer = onSelect();
                  if (answer instanceof Promise) return answer;
                  onClose();
                }}
              >
                {label}
              </Button>
            ))}
            {openPage === undefined ? null : (
              <Button
                kind="primary"
                icon={openPage.icon ?? ArrowUpRight}
                onClick={openPage.onSelect}
              >
                {openPage.label}
              </Button>
            )}
          </>
        )
      }
    >
      {picture}
      <Details>{facts}</Details>
      {more}
    </Drawer>
  );
}

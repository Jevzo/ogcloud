import { Button, cn } from "@ogcloud/ui";
import { Link, useLocation } from "@tanstack/react-router";
import { ChevronLeft, Search } from "lucide-react";
import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { DemoNote } from "../demo/demo-note.tsx";
import { demoMode } from "../demo/mode.ts";
import type { LiveState } from "../live.ts";
import { listSearchOf, navItemOf } from "../navigation.ts";

const LIVE_DOT: Record<LiveState, string> = {
  connected: "bg-success",
  connecting: "bg-info animate-pulse",
  reconnecting: "bg-warning animate-pulse",
  offline: "bg-danger",
};

// Both work everywhere; the one shown is the system's own.
const SHORTCUT = /Mac/.test(navigator.userAgent) ? "⌘K" : "Ctrl K";

export function Header({
  live,
  onSearch,
}: {
  live: LiveState;
  onSearch: () => void;
}) {
  const { t } = useTranslation("web");
  const { pathname, search } = useLocation();
  const section = navItemOf(pathname);
  const onList = section?.path === pathname;
  const [list, setList] = useState({ path: pathname, search });
  useEffect(() => {
    if (onList) setList({ path: pathname, search });
  }, [onList, pathname, search]);
  return (
    <header
      data-pinned=""
      className="glass sticky top-0 z-20 flex h-header items-center gap-3 border-border-subtle border-b px-4 [--og-glass-ground:var(--og-page)]"
    >
      {/* Detail and create pages lead back to their list; the page's own title names where one is (D-0231). */}
      <nav aria-label={t("shell.breadcrumbs")} className="min-w-0 flex-1">
        {section === undefined || onList ? null : (
          <Link
            to={section.path}
            // As it was left, filters included.
            search={
              list.path === section.path ? list.search : listSearchOf(pathname)
            }
            className="inline-flex h-control items-center gap-1 rounded-control px-1.5 font-label text-text-2 hover:bg-text/7 hover:text-text"
          >
            <ChevronLeft
              aria-hidden="true"
              size={14}
              strokeWidth={1.5}
              className="text-text-3"
            />
            {t(`nav.${section.label}`)}
          </Link>
        )}
      </nav>
      {demoMode ? <DemoNote /> : null}
      {/* A button, not a field: it opens the palette, where the search field is (D-0235). */}
      <Button
        icon={Search}
        onClick={onSearch}
        aria-keyshortcuts="Meta+K Control+K"
      >
        {t("shell.search")}
        <kbd className="rounded-small border border-border bg-surface-2 px-1.5 font-sans text-meta text-text-3">
          {SHORTCUT}
        </kbd>
      </Button>
      <span
        role="status"
        className="inline-flex items-center gap-1.5 text-small text-text-2"
      >
        <span
          aria-hidden="true"
          className={cn("size-2 rounded-full", LIVE_DOT[live])}
        />
        {t(`shell.live.${live}`)}
      </span>
    </header>
  );
}

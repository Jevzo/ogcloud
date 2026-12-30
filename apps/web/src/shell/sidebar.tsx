import { useCaseCounts, useOverviewGet } from "@ogcloud/api-client/react";
import { cn } from "@ogcloud/ui";
import { Link, useLocation } from "@tanstack/react-router";
import { Fragment, type ReactNode, useEffect, useRef } from "react";
import { useTranslation } from "react-i18next";
import { useAlerts } from "../alerts.ts";
import mascot from "../assets/mascot-64.png";
import { useFormat } from "../format.ts";
import {
  ADMIN_NAV,
  allowed,
  MODERATION_NAV,
  type NavItem,
  PRIMARY_NAV,
} from "../navigation.ts";
import { useCan } from "../permissions.ts";
import { useProblems } from "../problems.ts";
import { LIVE_REFRESH_MS } from "../timing.ts";

const SECTIONS = [
  { name: "moderating", items: MODERATION_NAV },
  { name: "administration", items: ADMIN_NAV },
] as const;

interface SidebarProps {
  permissions: readonly string[];
  account: ReactNode;
}

/** The navigation, attached at the left on the sunken colour (D-0231), always with its labels (D-0313). */
export function Sidebar({ permissions, account }: SidebarProps) {
  const { t } = useTranslation("web");
  const counts = useNavCounts();
  const { pathname } = useLocation();
  const pages = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (pages.current !== null) showCurrent(pages.current);
  }, [pathname, permissions]);
  return (
    <aside
      data-pinned=""
      aria-label="OgCloud"
      className="sticky top-0 flex h-screen w-sidebar shrink-0 flex-col overflow-hidden border-border-subtle border-r bg-sunken p-3"
    >
      <div className="mb-1 flex h-10 items-center gap-2.5 px-1.5">
        <img src={mascot} alt="" className="size-7.5 shrink-0" />
        <span className="text-wordmark">OgCloud</span>
      </div>
      {/* On a low window the pages scroll, so the account below stays in reach; the padding keeps focus rings whole. */}
      <div
        ref={pages}
        className="relative -m-1 min-h-0 flex-1 overflow-y-auto p-1"
      >
        <nav aria-label={t("nav.main")} className="flex flex-col gap-0.5">
          {allowed(PRIMARY_NAV, permissions).map((item) => (
            <NavLink key={item.path} item={item} count={counts[item.path]} />
          ))}
        </nav>
        {SECTIONS.map(({ name, items }) => {
          const open = allowed(items, permissions);
          const label = `nav-${name}`;
          return open.length === 0 ? null : (
            <Fragment key={name}>
              <div
                id={label}
                className="px-2.5 pt-3 pb-1 font-label text-meta text-text-3"
              >
                {t(`nav.${name}`)}
              </div>
              <nav aria-labelledby={label} className="flex flex-col gap-0.5">
                {open.map((item) => (
                  <NavLink
                    key={item.path}
                    item={item}
                    count={counts[item.path]}
                  />
                ))}
              </nav>
            </Fragment>
          );
        })}
      </div>
      <div className="mt-2 border-border-subtle border-t pt-2">{account}</div>
    </aside>
  );
}

/** Scrolls the current page's entry into view; `scrollIntoView` would move the page beside it as well. */
function showCurrent(pages: HTMLElement) {
  const entry = pages.querySelector<HTMLElement>("[aria-current=page]");
  if (entry === null) return;
  const end = entry.offsetTop + entry.offsetHeight;
  pages.scrollTop = Math.min(
    Math.max(pages.scrollTop, end - pages.clientHeight),
    entry.offsetTop,
  );
}

function NavLink({
  item,
  count,
}: {
  item: NavItem;
  count?: string | undefined;
}) {
  const { t } = useTranslation("web");
  return (
    <Link
      to={item.path}
      activeOptions={{ exact: item.path === "/" }}
      className={cn(
        "group relative flex h-nav-item items-center gap-2.5 whitespace-nowrap rounded-control px-2.5 font-label text-text-2 hover:bg-surface hover:text-text",
        // The active item: the tint, the accent, and a bar on its inner edge.
        "aria-[current=page]:bg-accent-soft aria-[current=page]:text-accent aria-[current=page]:before:absolute aria-[current=page]:before:inset-y-2 aria-[current=page]:before:left-0 aria-[current=page]:before:w-0.75 aria-[current=page]:before:rounded-full aria-[current=page]:before:bg-accent",
      )}
    >
      <item.icon
        aria-hidden="true"
        size={16}
        strokeWidth={1.5}
        className="shrink-0 group-aria-[current=page]:text-accent"
      />
      <span className="flex-1 truncate">{t(`nav.${item.label}`)}</span>
      {count === undefined ? null : (
        <span className="text-meta text-text-3 tabular-nums">{count}</span>
      )}
    </Link>
  );
}

/** Live counts beside Servers, Players, Activity and Cases, for those who may read them. */
function useNavCounts(): Partial<Record<NavItem["path"], string>> {
  const format = useFormat();
  const { unseen } = useAlerts();
  const problems = useProblems();
  const enabled = useCan("overview:read");
  const overview = useOverviewGet({
    query: { enabled, refetchInterval: LIVE_REFRESH_MS },
  });
  // Asked again and again, so whoever holds a case counts as around while their dashboard is open (D-0363).
  const cases = useCaseCounts(undefined, {
    query: {
      enabled: useCan("moderation:read"),
      refetchInterval: LIVE_REFRESH_MS,
    },
  });
  const data = overview.data?.data;
  const waiting = unseen + problems.length;
  const open = cases.data?.data.open ?? 0;
  const attention = {
    ...(waiting > 0 ? { "/activity": format.number(waiting) } : {}),
    ...(open > 0 ? { "/cases": format.number(open) } : {}),
  };
  if (data === undefined) return attention;
  const servers = Object.values(data.serversByState).reduce(
    (sum, count) => sum + count,
    0,
  );
  return {
    "/servers": format.number(servers),
    "/players": format.number(data.playersOnline),
    ...attention,
  };
}

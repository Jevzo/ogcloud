import { Link, type LinkProps } from "@tanstack/react-router";
import type { ReactNode } from "react";
import type { NavPath } from "./navigation.ts";
import { useCanOpen } from "./permissions.ts";

/** A tile that is the way into a list, so it rises under the pointer, for those who may open that. */
export function TileLink({
  to,
  search,
  children,
}: {
  to: NavPath;
  search?: LinkProps["search"];
  children: ReactNode;
}) {
  if (!useCanOpen(to))
    return <div className="[&>section]:h-full">{children}</div>;
  return (
    <Link
      to={to}
      {...(search !== undefined && { search })}
      className="lift block rounded-card [&>section]:h-full"
    >
      {children}
    </Link>
  );
}

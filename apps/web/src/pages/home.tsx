import { Navigate } from "@tanstack/react-router";
import { ALL_NAV, allowed } from "../navigation.ts";
import { useMe } from "../permissions.ts";
import { OverviewPage } from "./overview/overview-page.tsx";

/** Where a sign-in lands: the overview, or for a role that may not read it the first page it may open. */
export function Home() {
  const { permissions } = useMe();
  const first = allowed(ALL_NAV, permissions)[0]?.path ?? "/account";
  return first === "/" ? <OverviewPage /> : <Navigate to={first} replace />;
}

import type { ProblemView } from "@ogcloud/api-client";
import { useOverviewGet } from "@ogcloud/api-client/react";
import { useCan } from "./permissions.ts";

const NONE: readonly ProblemView[] = [];

/** What keeps the platform itself from working right now (D-0336); the sidebar's counts keep it fresh. */
export function useProblems(): readonly ProblemView[] {
  const overview = useOverviewGet({
    query: { enabled: useCan("overview:read") },
  });
  return overview.data?.data.problems ?? NONE;
}

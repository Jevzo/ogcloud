import { useRuntimeList } from "@ogcloud/api-client/react";
import { useCallback } from "react";
import { useCan } from "../../permissions.ts";

/** What a runtime profile is called, such as "Paper 26.3"; its id for a role that may not list them. */
export function useRuntimeName(): (profileId: string) => string {
  const runtimes = useRuntimeList({
    query: { enabled: useCan("network:read") },
  }).data?.data;
  return useCallback(
    (profileId) =>
      runtimes?.find(({ id }) => id === profileId)?.name ?? profileId,
    [runtimes],
  );
}

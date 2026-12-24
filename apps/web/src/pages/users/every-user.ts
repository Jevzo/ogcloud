import type { UserView } from "@ogcloud/api-client";
import {
  getUserListQueryKey,
  useUserListHook,
} from "@ogcloud/api-client/react";
import { useQuery } from "@tanstack/react-query";
import { PAGE_SIZE } from "../../paged.ts";

/** Every dashboard user, to find some of them by what the API cannot search for. */
export function useEveryUser(enabled: boolean) {
  const fetchUsers = useUserListHook();
  return useQuery({
    queryKey: [...getUserListQueryKey(), "every"],
    queryFn: async () => {
      const users: UserView[] = [];
      let cursor: string | null | undefined;
      do {
        const page = await fetchUsers({
          limit: PAGE_SIZE,
          ...(cursor == null ? {} : { cursor }),
        });
        users.push(...page.data.items);
        cursor = page.data.nextCursor;
      } while (cursor != null);
      return users;
    },
    enabled,
  });
}

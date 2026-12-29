import type { MeView, ModeratorView } from "@ogcloud/api-client";
import { createContext, useContext } from "react";
import { ALL_NAV, allowed, type NavPath } from "./navigation.ts";

const OWNER_ROLE = "owner";

/** The signed-in user from `/api/v1/me`, provided by the shell before any page renders. */
export const MeContext = createContext<MeView | null>(null);

export function useMe(): MeView {
  const me = useContext(MeContext);
  if (me === null)
    throw new Error("useMe is only available inside the app shell");
  return me;
}

/** Whether the signed-in user holds this API permission (D-0092). */
export function useCan(permission: string): boolean {
  return useMe().permissions.includes(permission);
}

/** The signed-in user as the API names them wherever it says who did something. */
export function useOwnActor(): string {
  return `user:${useMe().id}`;
}

/** Of what the team writes and adds, everybody deletes only their own, unless they may configure (D-0369). */
export function useMayDelete(): (author: ModeratorView) => boolean {
  const own = useOwnActor();
  const everything = useCan("moderation:configure");
  return ({ actor }) => everything || actor === own;
}

/** Whether the signed-in user may open the page at [path], so nothing links them to one that refuses them. */
export function useCanOpen(path: NavPath): boolean {
  return allowed(ALL_NAV, useMe().permissions).some(
    (item) => item.path === path,
  );
}

/** Only owners change roles, users' roles and OAuth clients (D-0094, D-0108). */
export function useIsOwner(): boolean {
  return isOwner(useMe());
}

export function isOwner(user: { roleId: string }): boolean {
  return user.roleId === OWNER_ROLE;
}

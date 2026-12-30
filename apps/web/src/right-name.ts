import type { TFunction } from "i18next";
import { isAction, isArea } from "./pages/roles/permission-picker.tsx";

/** An API permission in the role picker's words, "Users: View"; one it does not know stays as the API names it. */
export function rightName(permission: string, t: TFunction<"web">): string {
  const [area = "", action = ""] = permission.split(":");
  return isArea(area) && isAction(action)
    ? t("access.right", {
        area: t(`access.areas.${area}.name`),
        action: t(`access.actions.${action}`),
      })
    : permission;
}

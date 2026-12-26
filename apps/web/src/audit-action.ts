import type { ParseKeys } from "i18next";
import { useCallback } from "react";
import { useTranslation } from "react-i18next";

/** What a recorded action did, in plain words; one without any, as from a newer API, shows as it was recorded. */
export function useActionName(): (action: string) => string {
  const { t } = useTranslation("web");
  return useCallback(
    (action: string) =>
      t(`activity.actions.${action}` as ParseKeys<"web">, {
        defaultValue: action,
      }),
    [t],
  );
}

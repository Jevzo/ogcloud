import type { ParseKeys } from "i18next";
import { useCallback, useMemo } from "react";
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

/** Every action with a name of its own, by that name, to pick from; the API finds a recorded one only as it stands. */
export function useActionOptions(): { value: string; label: string }[] {
  const { t } = useTranslation("web");
  return useMemo(
    () =>
      Object.entries(t("activity.actions", { returnObjects: true }))
        .flatMap(([action, name]) =>
          typeof name === "string"
            ? [{ value: action, label: name }]
            : Object.entries(name).map(([event, label]) => ({
                value: `${action}.${event}`,
                label,
              })),
        )
        .sort((a, b) => a.label.localeCompare(b.label, "en")),
    [t],
  );
}

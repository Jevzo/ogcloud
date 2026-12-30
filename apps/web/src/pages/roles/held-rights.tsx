import { useTranslation } from "react-i18next";
import { actionName, areaName, heldAreas } from "../../rights.ts";

/** What a role or a client may do, a line for each area, for its drawer. */
export function HeldRights({
  permissions,
}: {
  permissions: readonly string[];
}) {
  const { t, i18n } = useTranslation("web");
  const and = new Intl.ListFormat(i18n.language, { type: "unit" });
  if (permissions.length === 0)
    return <span className="text-text-3">{t("access.none")}</span>;
  return (
    <ul className="flex flex-col gap-1">
      {heldAreas(permissions).map(([area, actions]) => (
        <li key={area}>
          {t("access.right", {
            area: areaName(area, t),
            action: and.format(actions.map((action) => actionName(action, t))),
          })}
        </li>
      ))}
    </ul>
  );
}

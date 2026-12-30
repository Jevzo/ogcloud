import { linkLook, Note } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { FileWarning } from "lucide-react";
import { useTranslation } from "react-i18next";
import { useCanOpen } from "../../permissions.ts";

/** Says that no server starts before an owner has accepted Minecraft's licence (D-0046), and leads to where. */
export function EulaNote() {
  const { t } = useTranslation("web");
  return (
    <Note
      tone="warning"
      icon={FileWarning}
      action={
        useCanOpen("/network") ? (
          <Link to="/network" className={linkLook}>
            {t("network.eula.review")}
          </Link>
        ) : undefined
      }
    >
      {t("network.eula.missing")}
    </Note>
  );
}

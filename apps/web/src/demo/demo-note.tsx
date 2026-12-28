import { Badge } from "@ogcloud/ui";
import { FlaskConical } from "lucide-react";
import { useTranslation } from "react-i18next";
import { INSTALL_GUIDE } from "./links.ts";

/** Says on every page that this is a demo, and leads on to the real thing. */
export function DemoNote() {
  const { t } = useTranslation("web");
  return (
    <p className="flex items-center gap-2 whitespace-nowrap text-small text-text-2">
      <Badge tone="highlight" icon={FlaskConical}>
        {t("demo.badge")}
      </Badge>
      {t("demo.note")}
      <a
        href={INSTALL_GUIDE}
        className="rounded-small font-label text-accent underline-offset-2 hover:underline"
      >
        {t("demo.install")}
      </a>
    </p>
  );
}

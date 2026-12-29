import { Card } from "@ogcloud/ui";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";

/** Beside a form: what it edits, as the game draws it. */
export function LookCard({ children }: { children: ReactNode }) {
  const { t } = useTranslation("web");
  return <Card title={t("permissions.look.title")}>{children}</Card>;
}

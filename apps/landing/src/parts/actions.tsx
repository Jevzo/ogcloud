import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { discordUrl, installUrl } from "../site.ts";

const KINDS = {
  primary: "border-transparent bg-accent text-on-accent hover:bg-accent-hover",
  secondary: "border-border-control bg-surface hover:bg-surface-2",
} as const;

/** A link that looks like the button it stands for. */
export function ActionLink({
  href,
  kind,
  children,
}: {
  href: string;
  kind: keyof typeof KINDS;
  children: ReactNode;
}) {
  return (
    <a
      href={href}
      className={`inline-flex h-12 items-center rounded-control border px-5 text-action font-label transition-colors duration-150 ${KINDS[kind]}`}
    >
      {children}
    </a>
  );
}

/** The two things a visitor can do next. */
export function Actions() {
  const { t } = useTranslation("landing");
  return (
    <div className="flex flex-wrap gap-3">
      <ActionLink href={installUrl} kind="primary">
        {t("actions.install")}
      </ActionLink>
      <ActionLink href={discordUrl} kind="secondary">
        {t("actions.discord")}
      </ActionLink>
    </div>
  );
}

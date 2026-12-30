import type { MenuGroup } from "@ogcloud/ui";
import type { TFunction } from "i18next";
import { FileText, Scale, ShieldCheck } from "lucide-react";
import { WEBSITE } from "./links.ts";

const PAGES = [
  { page: "imprint", icon: FileText, href: `${WEBSITE}/imprint/` },
  { page: "privacy", icon: ShieldCheck, href: `${WEBSITE}/privacy/` },
  { page: "thirdParty", icon: Scale, href: "/third-party.txt" },
] as const;

/** Who answers for the demo, as on the website and in the docs (D-0358), for the account menu. */
export function sitePages(t: TFunction<"web">): MenuGroup {
  return PAGES.map(({ page, icon, href }) => ({
    label: t(`demo.${page}`),
    icon,
    onSelect: () => window.location.assign(href),
  }));
}

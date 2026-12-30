import { Button, EmptyState, linkLook } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { Compass, Lock, RotateCw, TriangleAlert } from "lucide-react";
import { useContext } from "react";
import { useTranslation } from "react-i18next";
import { firstPageFor } from "../navigation.ts";
import { MeContext, useMe } from "../permissions.ts";
import { rightName } from "../right-name.ts";
import { FailurePage } from "./shell-failure.tsx";

/** For an address that leads nowhere. */
export function NotFound() {
  const { t } = useTranslation("web");
  return (
    <EmptyState
      wholePage
      icon={Compass}
      title={t("errors.notFound.title")}
      description={t("errors.notFound.description")}
      action={<FirstPageLink />}
    />
  );
}

/** For a page the role may not open, such as over a colleague's link: which right it needs, any one of [missing]. */
export function NotAllowed({ missing }: { missing: readonly string[] }) {
  const { t, i18n } = useTranslation("web");
  const either = new Intl.ListFormat(i18n.language, { type: "disjunction" });
  return (
    <EmptyState
      wholePage
      icon={Lock}
      title={t("errors.notAllowed.title")}
      description={t("errors.notAllowed.description", {
        rights: either.format(missing.map((right) => rightName(right, t))),
      })}
      action={<FirstPageLink />}
    />
  );
}

function FirstPageLink() {
  const { t } = useTranslation("web");
  const { path, label } = firstPageFor(useMe().permissions);
  return (
    <Link to={path} className={linkLook}>
      {t("errors.goTo", { page: t(`nav.${label}`) })}
    </Link>
  );
}

/**
 * For a page that broke while it was drawn, which React tells the console. In the shell the sidebar stays; without
 * it, the message stands alone. A reload also brings the version that fits the API after an update.
 */
export function Broken() {
  const { t } = useTranslation("web");
  const inShell = useContext(MeContext) !== null;
  const title = t("errors.broken.title");
  const description = t("errors.broken.description");
  const reload = (
    <Button
      kind={inShell ? "secondary" : "primary"}
      icon={RotateCw}
      onClick={() => window.location.reload()}
    >
      {t("errors.broken.reload")}
    </Button>
  );
  return inShell ? (
    <EmptyState
      wholePage
      icon={TriangleAlert}
      title={title}
      description={description}
      action={reload}
    />
  ) : (
    <FailurePage
      icon={TriangleAlert}
      title={title}
      text={description}
      actions={reload}
    />
  );
}

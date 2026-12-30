import type { GroupOverview } from "@ogcloud/api-client";
import { Button, Note, type Press } from "@ogcloud/ui";
import { CirclePlay, OctagonPause, TriangleAlert } from "lucide-react";
import type { ReactNode } from "react";
import { Trans, useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { DocsLink } from "../../links.tsx";
import { useCan } from "../../permissions.ts";

const HELP = "run/troubleshooting/#servers";
// How Kubernetes says that a container needed more than its memory limit.
const OUT_OF_MEMORY = "OOMKilled";

/**
 * Why a group's servers do not start and what to do about it: its starts are paused, or its newest one failed. Nothing
 * while they do. A single failure shows only where somebody looks at the group, not on the Overview.
 */
export function StartNote({
  group,
  title,
  onResume,
}: {
  group: GroupOverview;
  /** Names the group where the page does not. */
  title?: ReactNode;
  /** Lets starts go on; left out where the note stands beside something else to do. */
  onResume?: Press;
}) {
  const { t } = useTranslation("web");
  const canResume = useCan("groups:write");
  const { crashLoopPaused, lastFailure } = group;
  if (!crashLoopPaused && lastFailure == null) return null;
  return (
    <Note
      tone={crashLoopPaused ? "danger" : "warning"}
      icon={crashLoopPaused ? OctagonPause : TriangleAlert}
      action={
        crashLoopPaused && canResume && onResume !== undefined ? (
          <Button size="sm" icon={CirclePlay} onClick={onResume}>
            {t("groups.actions.resume")}
          </Button>
        ) : undefined
      }
    >
      <div className="font-label">
        {title ??
          t(crashLoopPaused ? "groups.starts.paused" : "groups.starts.failed")}
      </div>
      <div className="flex max-w-prose flex-col gap-1 text-small text-text-2">
        <span>
          {t(
            crashLoopPaused
              ? "groups.starts.pausedText"
              : "groups.starts.failedText",
          )}
        </span>
        {lastFailure == null ? null : (
          <span className="wrap-anywhere">
            <Trans
              t={t}
              i18nKey="groups.starts.when"
              components={{ ago: <Ago at={lastFailure.at} className="" /> }}
            />{" "}
            {/* Kubernetes' own words, which may hold what Trans would take for tags. */}
            {lastFailure.reason}
          </span>
        )}
        <span>
          {lastFailure?.reason.includes(OUT_OF_MEMORY) === true
            ? `${t("groups.starts.memory")} `
            : null}
          <Trans
            t={t}
            i18nKey="groups.starts.help"
            components={{ docs: <DocsLink page={HELP} /> }}
          />
        </span>
      </div>
    </Note>
  );
}

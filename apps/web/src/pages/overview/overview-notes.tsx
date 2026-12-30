import type { GroupOverview, OverviewView } from "@ogcloud/api-client";
import { linkLook, Note } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { TriangleAlert } from "lucide-react";
import { Trans, useTranslation } from "react-i18next";
import { GroupLink } from "../../links.tsx";
import { useCanOpen } from "../../permissions.ts";
import { StartNote } from "../groups/start-notes.tsx";
import { EulaNote } from "../network/eula-note.tsx";

/** What keeps players out or servers down right now, each with the way to what helps; nothing while all is well. */
export function OverviewNotes({
  data: { eulaAccepted, groups, problems },
  onResume,
}: {
  data: OverviewView;
  onResume: (group: GroupOverview) => unknown;
}) {
  const { t } = useTranslation("web");
  const canOpenActivity = useCanOpen("/activity");
  const paused = groups.filter((group) => group.crashLoopPaused);
  const [problem] = problems;
  if (problem === undefined && eulaAccepted && paused.length === 0) return null;
  return (
    <div className="flex flex-col gap-2">
      {problem === undefined ? null : (
        <Note
          tone="danger"
          icon={TriangleAlert}
          action={
            canOpenActivity ? (
              <Link
                to="/activity"
                search={{ section: "alerts" }}
                className={linkLook}
              >
                {t("overview.problems.action")}
              </Link>
            ) : undefined
          }
        >
          {problems.length === 1
            ? t(`problems.${problem.kind}.title`)
            : t("overview.problems.several", { count: problems.length })}
        </Note>
      )}
      {eulaAccepted ? null : <EulaNote />}
      {paused.map((group) => (
        <StartNote
          key={group.id}
          group={group}
          title={
            <Trans
              t={t}
              i18nKey="overview.paused"
              components={{ group: <GroupLink id={group.id} /> }}
            />
          }
          onResume={() => onResume(group)}
        />
      ))}
    </div>
  );
}

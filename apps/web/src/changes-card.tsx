import type { AuditEntryView } from "@ogcloud/api-client";
import { useLogAudit } from "@ogcloud/api-client/react";
import type { Tone } from "@ogcloud/ui";
import {
  ArrowRightLeft,
  Construction,
  Crown,
  Download,
  FileArchive,
  Gavel,
  History,
  type LucideIcon,
  RotateCw,
  StickyNote,
} from "lucide-react";
import { Trans, useTranslation } from "react-i18next";
import { ActorName } from "./actor.tsx";
import { useActionName } from "./audit-action.ts";
import { AuditTarget } from "./audit-target.tsx";
import { loadFailure } from "./errors.ts";
import { ActivityLink, EventItem, EventsCard } from "./event-item.tsx";
import { useCan } from "./permissions.ts";

const SHOWN = 6;
// Enough to fill the card after what stands elsewhere is left out.
const READ = 30;

const LOOKS: readonly { match: RegExp; icon: LucideIcon; tone: Tone }[] = [
  { match: /\/rank$/, icon: Crown, tone: "info" },
  { match: /\/transfer$/, icon: ArrowRightLeft, tone: "info" },
  { match: /\/punishments(\/|$)/, icon: Gavel, tone: "warning" },
  { match: /\/notes(\/|$)/, icon: StickyNote, tone: "neutral" },
  { match: /^GET \/api\/v1\/privacy\//, icon: Download, tone: "neutral" },
  { match: /\/maintenance$/, icon: Construction, tone: "warning" },
  { match: /\/restart$/, icon: RotateCw, tone: "info" },
  { match: /\/templates(\/|$)/, icon: FileArchive, tone: "info" },
];
const OTHER = { icon: History, tone: "neutral" } as const;

interface ChangesCardProps {
  /** Whose changes, or the changes of what, as the audit log is asked for them. */
  about: { actor: string } | { targetType?: string; targetId: string };
  /** False while the page still loads what they are about. */
  enabled?: boolean;
  /** The actions that have a card of their own on the page. */
  elsewhere?: RegExp;
}

/** What was done lately to a record, or by somebody, newest first, from the audit log (D-0213). */
export function ChangesCard({
  about,
  enabled = true,
  elsewhere,
}: ChangesCardProps) {
  const { t } = useTranslation("web");
  const canRead = useCan("logs:read");
  const audit = useLogAudit(
    { ...about, limit: elsewhere === undefined ? SHOWN : READ },
    { query: { enabled: enabled && canRead } },
  );
  if (!canRead) return null;
  const read = audit.data?.data.items ?? [];
  const entries = read
    .filter(({ action }) => elsewhere?.test(action) !== true)
    .slice(0, SHOWN);
  return (
    <EventsCard
      title={t("changes.title")}
      // What has a card of its own on the page may have pushed the rest out of what was read.
      empty={t(read.length === 0 ? "changes.empty" : "changes.emptyLately")}
      all={<ActivityLink section="audit" narrowed={about} />}
      loading={audit.isPending}
      failure={loadFailure(audit, t)}
    >
      {entries.map((entry) => (
        <ChangeItem key={entry.id} entry={entry} by={"actor" in about} />
      ))}
    </EventsCard>
  );
}

function ChangeItem({ entry, by }: { entry: AuditEntryView; by: boolean }) {
  const { t } = useTranslation("web");
  const nameOf = useActionName();
  const look = LOOKS.find(({ match }) => match.test(entry.action)) ?? OTHER;
  return (
    <EventItem
      icon={look.icon}
      tone={look.tone}
      title={nameOf(entry.action)}
      detail={
        by ? (
          <AuditTarget entry={entry} />
        ) : (
          <Trans
            t={t}
            i18nKey="changes.by"
            components={{ actor: <ActorName actor={entry.actor} /> }}
          />
        )
      }
      at={entry.occurredAt}
    />
  );
}

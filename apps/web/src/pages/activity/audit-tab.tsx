import type { AuditEntryView } from "@ogcloud/api-client";
import {
  getLogAuditQueryKey,
  useLogAuditHook,
} from "@ogcloud/api-client/react";
import {
  Combobox,
  columnsFor,
  DataTable,
  DateTimePicker,
  Drawer,
  EmptyState,
  FilterBar,
  Input,
} from "@ogcloud/ui";
import { ScrollText } from "lucide-react";
import { useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActorName } from "../../actor.tsx";
import { Ago } from "../../ago.tsx";
import { useActionName, useActionOptions } from "../../audit-action.ts";
import { actorColumn, agoColumn, monoColumn } from "../../columns.tsx";
import { DetailRow, Details, Mono } from "../../details.tsx";
import { loadFailure } from "../../errors.ts";
import { useHeld } from "../../held.ts";
import { useListFilters } from "../../list-filters.ts";
import { ListCard } from "../../list-page.tsx";
import { usePaged } from "../../paged.ts";
import { placeholderAudit } from "../../placeholders.ts";

const columns = columnsFor<AuditEntryView>();

// Only as the page writes them: `Date.parse` also takes what the API refuses.
const isTime = (value: string) => {
  const at = new Date(value);
  return !Number.isNaN(at.getTime()) && at.toISOString() === value;
};

// Who made a change, as the API takes and records it (Actor.kt).
const isActor = (value: string) =>
  /^(user|client|player|system):\S/i.test(value);

/** Named as the API takes them (D-0213); the times in ISO 8601. */
export const AUDIT_FILTERS = {
  rest: {
    actor: "",
    action: "",
    targetType: "",
    targetId: "",
    from: "",
    until: "",
  },
  takes: { actor: isActor, from: isTime, until: isTime },
};
type AuditFilter = keyof typeof AUDIT_FILTERS.rest;

/** Every change made through the API or in game, newest first, narrowed by who, what, which and when. */
export function AuditTab() {
  const { t } = useTranslation("web");
  const fetchAudit = useLogAuditHook();
  const nameOf = useActionName();
  const actions = useActionOptions();
  const { filters, settled, set, active, clear } =
    useListFilters(AUDIT_FILTERS);
  const audit = usePaged(getLogAuditQueryKey(settled), (page) =>
    fetchAudit({ ...settled, ...page }),
  );
  const [opened, setOpened] = useState<AuditEntryView | null>(null);
  // The six share the row, so they fit on one line from the smallest layout up.
  const textFilter = (
    key: AuditFilter,
    placeholder = t(`activity.audit.filter.${key}`),
    invalid = false,
  ) => (
    <Input
      mono
      className="min-w-0 flex-1 basis-0"
      aria-label={t(`activity.audit.filter.${key}`)}
      aria-invalid={invalid ? true : undefined}
      placeholder={placeholder}
      value={filters[key]}
      onChange={(event) => set(key, event.target.value)}
    />
  );
  const timeFilter = (key: "from" | "until") => (
    <DateTimePicker
      className="min-w-0 flex-1 basis-0"
      aria-label={t(`activity.audit.filter.${key}`)}
      placeholder={t(`activity.audit.filter.${key}`)}
      value={filters[key] === "" ? null : new Date(filters[key])}
      onChange={(time) => set(key, time?.toISOString() ?? "")}
      now={new Date()}
      past
    />
  );

  const auditColumns = useMemo(
    () =>
      columns.columns([
        agoColumn(
          columns,
          "occurredAt",
          t("activity.audit.when"),
          (entry) => entry.occurredAt,
        ),
        actorColumn(
          columns,
          "actor",
          t("activity.audit.actor"),
          (entry) => entry.actor,
        ),
        columns.accessor((entry) => nameOf(entry.action), {
          id: "action",
          header: () => t("activity.audit.action"),
        }),
        monoColumn(
          columns,
          "target",
          t("activity.audit.target"),
          (entry) => `${entry.targetType} ${entry.targetId}`.trim(),
          true,
        ),
      ]),
    [t, nameOf],
  );

  return (
    <div className="flex min-h-0 flex-col gap-6">
      <FilterBar onClear={active ? clear : undefined}>
        {textFilter(
          "actor",
          t("activity.audit.filter.actorExample"),
          filters.actor.trim() !== "" && !isActor(filters.actor.trim()),
        )}
        <div className="min-w-0 flex-[1.5] basis-0">
          <Combobox
            aria-label={t("activity.audit.filter.action")}
            options={actions}
            value={filters.action === "" ? undefined : filters.action}
            onValueChange={(action) => set("action", action)}
            placeholder={t("activity.audit.filter.action")}
          />
        </div>
        {textFilter("targetType")}
        {textFilter("targetId")}
        {timeFilter("from")}
        {timeFilter("until")}
      </FilterBar>
      <ListCard paged={audit}>
        <DataTable
          label={t("activity.tabs.audit")}
          data={audit.items}
          failure={loadFailure(audit, t)}
          columns={auditColumns}
          getRowId={(entry) => entry.id}
          placeholder={placeholderAudit}
          loading={audit.pending}
          partial={audit.hasMore}
          onRowOpen={setOpened}
          fills
          empty={
            <EmptyState
              icon={ScrollText}
              title={t("activity.audit.empty")}
              description={t("activity.audit.emptyDescription")}
            />
          }
        />
      </ListCard>
      <AuditDrawer entry={opened} onClose={() => setOpened(null)} />
    </div>
  );
}

/** One change in full, read-only: who made it, what it did to what, and what it carried (D-0231). */
function AuditDrawer({
  entry: current,
  onClose,
}: {
  entry: AuditEntryView | null;
  onClose: () => void;
}) {
  const { t } = useTranslation("web");
  const nameOf = useActionName();
  // The drawer slides out still showing what it showed.
  const entry = useHeld(current);
  if (entry === null) return null;
  const metadata = Object.entries(entry.metadata);
  return (
    <Drawer
      open={current !== null}
      onOpenChange={(open) => (open ? undefined : onClose())}
      title={nameOf(entry.action)}
    >
      <Details>
        <DetailRow label={t("activity.audit.when")}>
          <Ago at={entry.occurredAt} className="" />
        </DetailRow>
        <DetailRow label={t("activity.audit.actor")}>
          <span className="flex flex-col">
            <ActorName actor={entry.actor} />
            <Mono className="break-all text-text-3">{entry.actor}</Mono>
          </span>
        </DetailRow>
        <DetailRow label={t("activity.audit.target")}>
          <Mono className="break-all">
            {`${entry.targetType} ${entry.targetId}`.trim()}
          </Mono>
        </DetailRow>
        <DetailRow label={t("activity.audit.recordedAs")}>
          <Mono className="break-all">{entry.action}</Mono>
        </DetailRow>
      </Details>
      {metadata.length === 0 ? null : (
        <section className="flex flex-col gap-2">
          <h3 className="text-heading">{t("activity.audit.details")}</h3>
          <Details>
            {metadata.map(([key, value]) => (
              <DetailRow key={key} label={key}>
                <Mono className="break-all">{value}</Mono>
              </DetailRow>
            ))}
          </Details>
        </section>
      )}
    </Drawer>
  );
}

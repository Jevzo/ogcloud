import type { AuditEntryView } from "@ogcloud/api-client";
import {
  getLogAuditQueryKey,
  useLogAuditHook,
} from "@ogcloud/api-client/react";
import {
  Combobox,
  columnsFor,
  DateTimePicker,
  FilterBar,
  Input,
} from "@ogcloud/ui";
import { FileSearch, ScrollText, UserSearch } from "lucide-react";
import { type ReactNode, useMemo } from "react";
import { useTranslation } from "react-i18next";
import { ActorName } from "../../actor.tsx";
import { Ago } from "../../ago.tsx";
import { useActionName, useActionOptions } from "../../audit-action.ts";
import { AuditTarget, useTargetOptions } from "../../audit-target.tsx";
import { actorColumn, agoColumn } from "../../columns.tsx";
import { DetailRow, Details, Mono } from "../../details.tsx";
import { useListFilters } from "../../list-filters.ts";
import { usePaged } from "../../paged.ts";
import { placeholderAudit } from "../../placeholders.ts";
import { RecordList } from "../../record-list.tsx";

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

// The six share one row from the smallest layout up, and grow no wider than what they hold needs.
const FILTER = "min-w-0 max-w-52 flex-1 basis-0";

/** What was changed, as the log names it: "groups bedwars". */
const recordedTarget = ({ targetType, targetId }: AuditEntryView) =>
  `${targetType} ${targetId}`.trim();

/** Every change made through the API or in game, newest first, narrowed by who, what, which and when. */
export function AuditTab() {
  const { t } = useTranslation("web");
  const fetchAudit = useLogAuditHook();
  const nameOf = useActionName();
  const actions = useActionOptions();
  const targets = useTargetOptions();
  const { filters, settled, set, active, clear, only } =
    useListFilters(AUDIT_FILTERS);
  const audit = usePaged(getLogAuditQueryKey(settled), (page) =>
    fetchAudit({ ...settled, ...page }),
  );
  // Both as `toISOString` writes them, so they compare as they are.
  const backwards =
    filters.from !== "" &&
    filters.until !== "" &&
    filters.until <= filters.from;
  const textFilter = (
    key: "actor" | "targetId",
    placeholder = t(`activity.audit.filter.${key}`),
    invalid = false,
  ) => (
    <Input
      mono
      className={FILTER}
      aria-label={t(`activity.audit.filter.${key}`)}
      aria-invalid={invalid ? true : undefined}
      placeholder={placeholder}
      value={filters[key]}
      onChange={(event) => set(key, event.target.value)}
    />
  );
  const choice = (
    key: "action" | "targetType",
    options: ReturnType<typeof useActionOptions>,
  ) => (
    <div className={FILTER}>
      <Combobox
        aria-label={t(`activity.audit.filter.${key}`)}
        options={options}
        value={filters[key] === "" ? undefined : filters[key]}
        onValueChange={(value) => set(key, value)}
        placeholder={t(`activity.audit.filter.${key}`)}
      />
    </div>
  );
  const timeFilter = (key: "from" | "until") => (
    <DateTimePicker
      className={FILTER}
      aria-label={t(`activity.audit.filter.${key}`)}
      aria-invalid={backwards ? true : undefined}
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
        columns.accessor(recordedTarget, {
          id: "target",
          header: () => t("activity.audit.target"),
          meta: { text: "rest" },
          cell: (cell) => <AuditTarget entry={cell.row.original} />,
        }),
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
        {choice("action", actions)}
        {choice("targetType", targets)}
        {textFilter("targetId")}
        {timeFilter("from")}
        {timeFilter("until")}
      </FilterBar>
      <RecordList
        label={t("activity.tabs.audit")}
        list={audit}
        columns={auditColumns}
        getRowId={(entry) => entry.id}
        placeholder={placeholderAudit}
        empty={{
          icon: ScrollText,
          title: t("activity.audit.empty"),
          description: t("activity.audit.emptyDescription"),
          narrowed: active
            ? {
                title: t(
                  backwards
                    ? "activity.audit.backwards"
                    : "activity.audit.noMatch",
                ),
                description: t("activity.audit.emptyDescription"),
                clear,
              }
            : undefined,
        }}
        actions={(entry) => [
          [
            {
              label: t("activity.audit.byThem"),
              icon: UserSearch,
              inline: true,
              onSelect: () => only({ actor: entry.actor }),
            },
            ...(entry.targetId === ""
              ? []
              : [
                  {
                    label: t("activity.audit.aboutIt"),
                    icon: FileSearch,
                    inline: true,
                    onSelect: () =>
                      only({
                        targetType: entry.targetType,
                        targetId: entry.targetId,
                      }),
                  },
                ]),
          ],
        ]}
        drawer={(entry) => ({
          title: nameOf(entry.action),
          facts: <AuditFacts entry={entry} />,
          more: <Carried metadata={entry.metadata} />,
        })}
      />
    </div>
  );
}

/** A change as it was recorded, under the names of who made it and of what it changed. */
function AuditFacts({ entry }: { entry: AuditEntryView }) {
  const { t } = useTranslation("web");
  return (
    <>
      <DetailRow label={t("activity.audit.when")}>
        <Ago at={entry.occurredAt} className="" />
      </DetailRow>
      <DetailRow label={t("activity.audit.actor")}>
        <Recorded as={entry.actor}>
          <ActorName actor={entry.actor} />
        </Recorded>
      </DetailRow>
      <DetailRow label={t("activity.audit.target")}>
        <Recorded as={recordedTarget(entry)}>
          <AuditTarget entry={entry} />
        </Recorded>
      </DetailRow>
      <DetailRow label={t("activity.audit.recordedAs")}>
        <Mono className="break-all">{entry.action}</Mono>
      </DetailRow>
    </>
  );
}

function Recorded({ as, children }: { as: string; children: ReactNode }) {
  return (
    <span className="flex flex-col">
      <span>{children}</span>
      <Mono className="break-all text-text-3">{as}</Mono>
    </span>
  );
}

/** What a change carried, such as the fields it changed, by the API's names (D-0330). */
function Carried({ metadata }: Pick<AuditEntryView, "metadata">) {
  const { t } = useTranslation("web");
  const values = Object.entries(metadata);
  return values.length === 0 ? null : (
    <section className="flex flex-col gap-2">
      <h3 className="text-heading">{t("activity.audit.details")}</h3>
      <Details>
        {values.map(([key, value]) => (
          <DetailRow key={key} label={key}>
            <Mono className="break-all">{value}</Mono>
          </DetailRow>
        ))}
      </Details>
    </section>
  );
}

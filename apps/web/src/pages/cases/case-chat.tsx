import type { CaseDetailsView, CaseReportView } from "@ogcloud/api-client";
import { Card, cn, Segmented } from "@ogcloud/ui";
import { Lock } from "lucide-react";
import {
  Fragment,
  type ReactNode,
  useLayoutEffect,
  useRef,
  useState,
} from "react";
import { useTranslation } from "react-i18next";
import { useFormat } from "../../format.ts";
import { reportIcon } from "./case-look.tsx";

type Line = CaseDetailsView["chat"][number];

const SHOWN = ["everybody", "player"] as const;
type Shown = (typeof SHOWN)[number];

/**
 * What was written before each report, as one conversation in the order it happened: the reported player's lines
 * marked, private ones named as such, and the reports where they came in (D-0365).
 */
export function CaseChat({ details }: { details: CaseDetailsView }) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const { case: view, chat, reports, chatPending } = details;
  const [shown, setShown] = useState<Shown>("everybody");
  const isTheirs = (line: Line) => line.playerUuid === view.playerUuid;
  const lines = shown === "player" ? chat.filter(isTheirs) : chat;
  const moments = [
    ...lines.map((line, index) => ({
      at: line.saidAt,
      key: `line:${line.id}`,
      row: (
        <ChatLine
          line={line}
          marked={isTheirs(line)}
          elsewhere={line.serverName !== lines[index - 1]?.serverName}
        />
      ),
    })),
    ...reports.map((report) => ({
      at: report.reportedAt,
      key: `report:${report.id}`,
      row: <ReportMark report={report} />,
    })),
  ]
    .sort((a, b) => Date.parse(a.at) - Date.parse(b.at))
    .map((moment) => ({ ...moment, day: format.date(new Date(moment.at)) }));
  const note = chatPending
    ? t("cases.chat.pending")
    : chat.length === 0
      ? t("cases.chat.none")
      : reports.some(({ heldBack }) => heldBack != null)
        ? t("cases.chat.unread")
        : undefined;
  return (
    <Card
      title={t("cases.chat.title")}
      actions={
        chat.length === 0 ? undefined : (
          <Segmented
            size="sm"
            label={t("cases.chat.shown")}
            options={SHOWN.map((value) => ({
              value,
              label: t(`cases.chat.${value}`, { name: view.playerName }),
            }))}
            value={shown}
            onValueChange={setShown}
          />
        )
      }
    >
      <div className="flex flex-col gap-3">
        {chat.length === 0 ? null : (
          <Transcript label={t("cases.chat.title")} length={moments.length}>
            {moments.map(({ key, at, day, row }, index) => (
              <Fragment key={key}>
                {day === moments[index - 1]?.day ? null : <DayMark day={day} />}
                <li className="grid grid-cols-[4.5rem_minmax(0,1fr)] items-baseline gap-x-3">
                  <Clock at={at} />
                  {row}
                </li>
              </Fragment>
            ))}
          </Transcript>
        )}
        {note === undefined ? null : (
          <p aria-live="polite" className="text-small text-text-3">
            {note}
          </p>
        )}
      </div>
    </Card>
  );
}

/** So close to the end counts as being there, since a browser rounds what it scrolled. */
const END_PX = 8;

/**
 * A long conversation scrolls in its card and begins at its end, where the last report came in. It stays there while
 * more comes in, unless somebody reads further up.
 */
function Transcript({
  label,
  length,
  children,
}: {
  label: string;
  length: number;
  children: ReactNode;
}) {
  const box = useRef<HTMLDivElement>(null);
  const atEnd = useRef(true);
  useLayoutEffect(() => {
    if (atEnd.current) box.current?.scrollTo({ top: box.current.scrollHeight });
  }, [length]);
  return (
    <section
      ref={box}
      aria-label={label}
      // biome-ignore lint/a11y/noNoninteractiveTabindex: the keyboard scrolls it
      tabIndex={0}
      onScroll={({
        currentTarget: { scrollHeight, scrollTop, clientHeight },
      }) => {
        atEnd.current = scrollHeight - scrollTop - clientHeight <= END_PX;
      }}
      className="-mx-2 max-h-120 overflow-y-auto rounded-control"
    >
      <ol className="flex flex-col">{children}</ol>
    </section>
  );
}

/** The times below it say no date. */
function DayMark({ day }: { day: string }) {
  return (
    <li className="py-1 pl-2 font-label text-meta text-text-3">
      <span data-skeleton="">{day}</span>
    </li>
  );
}

function Clock({ at }: { at: string }) {
  const format = useFormat();
  const moment = new Date(at);
  return (
    <time
      dateTime={at}
      title={format.dateTime(moment)}
      data-skeleton=""
      className="pl-2 text-right text-meta text-text-3 tabular-nums"
    >
      {format.clock(moment)}
    </time>
  );
}

function ChatLine({
  line: { playerName, recipientName, serverName, text },
  marked,
  elsewhere,
}: {
  line: Line;
  /** Written by whom the case is about. */
  marked: boolean;
  /** Not on the server of the line before, so it says where. */
  elsewhere: boolean;
}) {
  const { t } = useTranslation("web");
  return (
    <div
      className={cn(
        "flex items-baseline gap-3 border-l-3 py-1 pr-2 pl-3",
        marked
          ? "border-accent bg-surface-2 text-text"
          : "border-transparent text-text-2",
      )}
    >
      <p data-skeleton="" className="min-w-0 flex-1 wrap-anywhere">
        <span className={marked ? "font-bold" : "font-label"}>
          {playerName}
        </span>{" "}
        {recipientName == null ? null : (
          <span className="inline-flex items-baseline gap-1 text-small text-text-3">
            <Lock aria-hidden="true" size={12} className="self-center" />
            {recipientName === ""
              ? t("cases.chat.private")
              : t("cases.chat.privateTo", { name: recipientName })}
          </span>
        )}{" "}
        {text}
      </p>
      {elsewhere ? (
        <span className="shrink-0 font-mono text-meta text-text-3">
          {serverName}
        </span>
      ) : null}
    </div>
  );
}

function ReportMark({ report }: { report: CaseReportView }) {
  const { t } = useTranslation("web");
  const { reason, heldBack } = report;
  const Mark = reportIcon(report);
  return (
    <p className="flex items-center gap-1.5 py-1 pl-3.75 font-label text-small text-warning">
      <Mark aria-hidden="true" size={13} strokeWidth={2} />
      {t(heldBack == null ? "cases.chat.reported" : "cases.chat.filtered", {
        reason,
      })}
    </p>
  );
}

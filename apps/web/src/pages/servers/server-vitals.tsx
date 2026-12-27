import type { ServerVitalsView } from "@ogcloud/api-client";
import { KpiTile } from "@ogcloud/ui";
import { TriangleAlert } from "lucide-react";
import { useTranslation } from "react-i18next";
import { DetailRow } from "../../details.tsx";
import { useFormat } from "../../format.ts";

/** The game runs 20 ticks a second; below this players feel it. */
const LAGGING_BELOW = 18;

/** A server's tick rate in a list or a drawer, marked while it lags; proxies have none. */
export function Tps({ tps }: { tps: number | null | undefined }) {
  const { t } = useTranslation("web");
  const format = useFormat();
  if (tps == null) return <span className="text-text-2">—</span>;
  if (tps >= LAGGING_BELOW) return format.tenths(tps);
  return (
    <span className="inline-flex items-center gap-1 text-warning">
      <TriangleAlert aria-hidden="true" size={12} strokeWidth={2} />
      <span className="sr-only">{t("servers.vitals.lagging")}</span>
      {format.tenths(tps)}
    </span>
  );
}

/** The tiles of a server that has reported: how it ticks, unless it is a proxy, and the memory Java uses. */
export function VitalsTiles({ vitals }: { vitals: ServerVitalsView }) {
  const { t } = useTranslation("web");
  const format = useFormat();
  return (
    <>
      {vitals.tps == null ? null : (
        <KpiTile
          label={t("servers.vitals.tps")}
          value={vitals.tps}
          format={format.tenths}
          caption={
            vitals.mspt == null
              ? undefined
              : t("servers.vitals.tick", { millis: format.tenths(vitals.mspt) })
          }
          warn={vitals.tps < LAGGING_BELOW}
          restless
        />
      )}
      <KpiTile
        label={t("servers.vitals.memory")}
        value={vitals.memoryUsedBytes}
        format={format.memory}
        caption={t("servers.vitals.heap", {
          max: format.memory(vitals.memoryMaxBytes),
        })}
        restless
      />
    </>
  );
}

/** The same in a drawer's rows. */
export function VitalsRows({ vitals }: { vitals: ServerVitalsView }) {
  const { t } = useTranslation("web");
  const format = useFormat();
  return (
    <>
      {vitals.tps == null ? null : (
        <DetailRow label={t("servers.vitals.tps")}>
          <Tps tps={vitals.tps} />
        </DetailRow>
      )}
      <DetailRow label={t("servers.vitals.memory")}>
        {format.memory(vitals.memoryUsedBytes)}{" "}
        <span className="text-meta text-text-3">
          {t("servers.vitals.heap", {
            max: format.memory(vitals.memoryMaxBytes),
          })}
        </span>
      </DetailRow>
    </>
  );
}

import type { GroupSettings, GroupViewType } from "@ogcloud/api-client";
import { Card } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { DetailRow, Details, Unknown } from "../../details.tsx";
import { type Formats, useFormat } from "../../format.ts";
import { GIB, quantityOf } from "../../quantity.ts";

const HUNDREDTHS = 100;

/** GiB as the form shows them: two decimals at most, in the interface's digits. */
function gibText(format: Formats, gib: number): string {
  return format.number(Math.round(gib * HUNDREDTHS) / HUNDREDTHS);
}

/** What a new group could hold at its most, from the form as it is filled in (D-0231). */
export function CapacitySummary({
  type,
  settings,
}: {
  type: GroupViewType;
  settings: GroupSettings;
}) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const { maxInstances, playersPerServer } = settings.scaling;
  const bytes = quantityOf(settings.resources.memoryLimit);
  const gib = bytes === null ? null : bytes / GIB;
  // An emptied or unfinished number field holds none.
  const servers = Number.isNaN(maxInstances) ? null : maxInstances;
  const amount = (value: number) => gibText(format, value);
  return (
    <Card title={t("groups.create.capacity")}>
      <Details>
        <DetailRow label={t("groups.create.servers")}>
          {servers === null ? <Unknown /> : format.number(servers)}
        </DetailRow>
        <DetailRow label={t("groups.create.slots")}>
          {servers === null || Number.isNaN(playersPerServer) ? (
            <Unknown />
          ) : (
            t("groups.create.slotsValue", {
              slots: format.number(servers * playersPerServer),
              each: format.number(playersPerServer),
            })
          )}
        </DetailRow>
        <DetailRow label={t("groups.create.memory")}>
          {gib === null || servers === null ? (
            <Unknown />
          ) : (
            t("groups.create.memoryValue", {
              total: amount(gib * servers),
              each: amount(gib),
            })
          )}
        </DetailRow>
      </Details>
      {type === "STATIC" ? null : (
        <p className="mt-3 text-small text-text-3">
          {t("groups.create.capacityHint")}
        </p>
      )}
    </Card>
  );
}

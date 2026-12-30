import { Select } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { useRanks } from "./ranks.ts";

// No rank's id can be "*", so it stands for every rank.
export const ALL_RANKS = "*";

/** Narrows a list to those who hold one rank, or shows everybody. */
export function RankFilter({
  value,
  onValueChange,
}: {
  value: string;
  onValueChange: (rankId: string) => void;
}) {
  const { t } = useTranslation("web");
  const ranks = useRanks().map(({ id, settings }) => ({
    value: id,
    label: settings.name,
  }));
  // The address may name a rank that is gone, or one this role may not see; the list is narrowed to it all the same.
  const named =
    value === ALL_RANKS || ranks.some((rank) => rank.value === value)
      ? ranks
      : [...ranks, { value, label: value }];
  if (named.length === 0) return null;
  return (
    <Select
      className="w-48"
      aria-label={t("permissions.filter.label")}
      options={[
        { value: ALL_RANKS, label: t("permissions.filter.all") },
        ...named,
      ]}
      value={value}
      onValueChange={onValueChange}
    />
  );
}

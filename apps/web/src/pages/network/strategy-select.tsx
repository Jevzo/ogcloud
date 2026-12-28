import { Field, Select } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { ROUTING_STRATEGIES } from "./routing.ts";

type Strategy = (typeof ROUTING_STRATEGIES)[number];

// No strategy is called "*", so it stands for the network's own.
const NETWORKS = "*";

/** How a move into a group picks the server: a strategy of its own, or the network's. */
export function StrategySelect({
  value,
  onValueChange,
  disabled = false,
}: {
  value: Strategy | null | undefined;
  onValueChange: (strategy: Strategy | null) => void;
  disabled?: boolean;
}) {
  const { t } = useTranslation("web");
  return (
    <Field label={t("network.routing.placedBy")}>
      {(control) => (
        <Select
          {...control}
          disabled={disabled}
          options={[
            { value: NETWORKS, label: t("network.routing.networks") },
            ...ROUTING_STRATEGIES.map((strategy) => ({
              value: strategy,
              label: t(`network.routing.names.${strategy}`),
            })),
          ]}
          value={value ?? NETWORKS}
          onValueChange={(chosen) =>
            onValueChange(
              ROUTING_STRATEGIES.find((strategy) => strategy === chosen) ??
                null,
            )
          }
        />
      )}
    </Field>
  );
}

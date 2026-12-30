import type { TransferActionView } from "@ogcloud/api-client";
import { useTranslation } from "react-i18next";
import { GroupLink } from "../../links.tsx";

/** The group a click or a portal leads to, and how its server is picked when not as in the rest of the network. */
export function LeadsTo({
  groupId,
  strategy,
}: {
  groupId: string;
  strategy: TransferActionView["routingStrategy"] | undefined;
}) {
  const { t } = useTranslation("web");
  return (
    <span className="inline-flex items-baseline gap-2">
      <GroupLink id={groupId} />
      {strategy == null ? null : (
        <span className="text-meta text-text-3">
          {t(`network.routing.names.${strategy}`)}
        </span>
      )}
    </span>
  );
}

import { EmptyState, PageHeader } from "@ogcloud/ui";
import { Network } from "lucide-react";
import { useTranslation } from "react-i18next";

/** The networks this computer knows, each opened in a window of its own. */
export function NetworksPage() {
  const { t } = useTranslation("desktop");
  return (
    <main className="flex min-h-screen flex-col gap-6 px-6 pt-5 pb-8">
      <PageHeader title={t("networks.title")} />
      <EmptyState
        icon={Network}
        title={t("networks.none")}
        description={t("networks.noneHint")}
      />
    </main>
  );
}

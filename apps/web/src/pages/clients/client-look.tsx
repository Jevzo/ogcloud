import type { OAuthClientView } from "@ogcloud/api-client";
import {
  getOauthClientListQueryKey,
  useOauthClientDelete,
} from "@ogcloud/api-client/react";
import { Badge } from "@ogcloud/ui";
import { AppWindow, Bot } from "lucide-react";
import { useTranslation } from "react-i18next";
import { useDeleteRecord } from "../../delete-action.tsx";

/** Whether it is one of OgCloud's own apps, whose rights are their user's, or a machine client. */
export function ClientBadge({ client }: { client: OAuthClientView }) {
  const { t } = useTranslation("web");
  return client.firstParty ? (
    <Badge tone="neutral" icon={AppWindow}>
      {t("clients.firstParty")}
    </Badge>
  ) : (
    <Badge tone="neutral" icon={Bot}>
      {t("clients.machine")}
    </Badge>
  );
}

/** Deleting a machine client ends what runs with it. */
export function useDeleteClient(onDeleted?: () => void) {
  const { t } = useTranslation("web");
  const remove = useOauthClientDelete();
  return useDeleteRecord<OAuthClientView>({
    label: t("clients.detail.delete"),
    name: ({ name }) => name,
    description: t("clients.detail.deleteDescription"),
    remove: ({ clientId }) => remove.mutateAsync({ clientId }),
    listPaths: [getOauthClientListQueryKey()[0]],
    onDeleted,
  });
}

import type {
  OAuthClientCredentials,
  OAuthClientView,
} from "@ogcloud/api-client";
import { useOauthClientRotateSecret } from "@ogcloud/api-client/react";
import {
  Button,
  ConfirmDialog,
  CopyField,
  Dialog,
  type MenuItem,
  Note,
} from "@ogcloud/ui";
import { KeyRound, TriangleAlert } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { usePendingAction } from "../../pending-action.ts";

/** Where a client gets its tokens: the API answers on the dashboard's own address (D-0098). */
export function TokenAddress({ hint }: { hint?: string }) {
  const { t } = useTranslation("web");
  return (
    <CopyField
      value={`${window.location.origin}/oauth2/token`}
      label={t("clients.tokens.address")}
      hint={hint}
    />
  );
}

/** A machine client's id and secret, shown once: OgCloud keeps only the secret's hash (D-0040). */
export function SecretDialog({
  credentials,
  onClose,
}: {
  credentials: OAuthClientCredentials | null;
  onClose: () => void;
}) {
  const { t } = useTranslation("web");
  return (
    <Dialog
      open={credentials !== null}
      onOpenChange={(open) => (open ? undefined : onClose())}
      // The secret is shown only here, once; only Done, after it was copied, closes it.
      dismissible={false}
      title={t("clients.secret.title", { name: credentials?.name ?? "" })}
      description={t("clients.secret.description")}
      footer={
        <Button kind="primary" onClick={onClose}>
          {t("clients.secret.done")}
        </Button>
      }
    >
      <Note tone="warning" icon={TriangleAlert}>
        {t("clients.secret.once")}
      </Note>
      <CopyField
        value={credentials?.clientId ?? ""}
        label={t("clients.columns.clientId")}
      />
      <CopyField
        value={credentials?.clientSecret ?? ""}
        label={t("clients.secret.secret")}
      />
      <TokenAddress />
    </Dialog>
  );
}

/** Gives a machine client a new secret, from its row or its own page, and shows that once. */
export function useRotateSecret(): {
  itemFor: (client: OAuthClientView) => MenuItem;
  dialogs: ReactNode;
} {
  const { t } = useTranslation("web");
  const pending = usePendingAction<"rotate", OAuthClientView>();
  const [rotated, setRotated] = useState<OAuthClientCredentials | null>(null);
  const { target } = pending;
  const rotate = useSend(useOauthClientRotateSecret().mutateAsync, {
    record: () => target?.name ?? "",
    onDone: ({ data }) => setRotated(data),
  });
  return {
    itemFor: (client) => ({
      label: t("clients.detail.rotate"),
      icon: KeyRound,
      inline: true,
      onSelect: () => pending.open("rotate", client),
    }),
    dialogs: (
      <>
        {target === undefined ? null : (
          <ConfirmDialog
            open={pending.isOpen("rotate")}
            onOpenChange={pending.onOpenChange}
            title={t("clients.detail.rotateTitle", { name: target.name })}
            description={t("clients.detail.rotateDescription")}
            confirmLabel={t("clients.detail.rotate")}
            // The old secret stops working at once, which cannot be undone (D-0210).
            typedName={target.name}
            onConfirm={() => rotate({ clientId: target.clientId })}
          />
        )}
        <SecretDialog credentials={rotated} onClose={() => setRotated(null)} />
      </>
    ),
  };
}

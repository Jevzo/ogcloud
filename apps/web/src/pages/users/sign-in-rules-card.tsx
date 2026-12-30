import {
  getSignInRuleGetQueryKey,
  useSignInRuleGet,
  useSignInRuleUpdate,
} from "@ogcloud/api-client/react";
import { Card, ConfirmDialog, Loading, Switch } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { loadFailure, useSend } from "../../errors.ts";
import { LoadFailed } from "../../load-failed.tsx";
import { useIsOwner, useMe } from "../../permissions.ts";

/** Who may use the dashboard beyond holding a role (D-0229): owners change it, other user managers see it. */
export function SignInRulesCard() {
  const { t } = useTranslation("web");
  const queries = useQueryClient();
  const isOwner = useIsOwner();
  const me = useMe();
  const rules = useSignInRuleGet();
  const update = useSignInRuleUpdate();
  const [confirming, setConfirming] = useState(false);
  const failure = loadFailure(rules, t);

  const save = useSend(
    (requireMinecraftLink: boolean) =>
      update.mutateAsync({ data: { requireMinecraftLink } }),
    {
      done: (_, required) =>
        t(
          required
            ? "users.signInRules.required"
            : "users.signInRules.notRequired",
        ),
      onDone: (saved) =>
        queries.setQueryData(getSignInRuleGetQueryKey(), saved),
    },
  );

  return (
    <Card title={t("users.signInRules.title")}>
      {failure !== undefined && rules.data === undefined ? (
        <LoadFailed failure={failure} />
      ) : (
        <Loading when={rules.data === undefined}>
          <Switch
            label={t("users.signInRules.link")}
            description={t(
              isOwner
                ? "users.signInRules.linkHint"
                : "users.signInRules.ownersOnly",
            )}
            checked={rules.data?.data.requireMinecraftLink ?? false}
            disabled={!isOwner || update.isPending}
            // Turning it on can shut people out, the owner included, so it asks first; turning it off does not.
            onCheckedChange={(required) =>
              required ? setConfirming(true) : void save(false)
            }
          />
        </Loading>
      )}
      <ConfirmDialog
        open={confirming}
        onOpenChange={setConfirming}
        title={t("users.signInRules.confirmTitle")}
        description={t(
          me.linkedPlayerName == null
            ? "users.signInRules.confirmUnlinked"
            : "users.signInRules.confirm",
        )}
        confirmLabel={t("users.signInRules.confirmLabel")}
        onConfirm={() => save(true)}
      />
    </Card>
  );
}

import type { MeView } from "@ogcloud/api-client";
import {
  useMeConfirmMinecraftLink,
  useMeRequestMinecraftLink,
} from "@ogcloud/api-client/react";
import {
  BrandedPage,
  Button,
  CheckedField,
  CheckedForm,
  Input,
  Note,
  useCheck,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { Link2, LogOut, RotateCcw } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { refusalOf } from "../errors.ts";
import { HttpStatus, statusOf } from "../http.ts";
import { useSession, useSignOut } from "../session-context.ts";

/**
 * A user whose token carries no permissions: either the network requires a linked Minecraft account and this one
 * has none (D-0094, D-0106), or the role grants nothing.
 */
export function LinkRequired({ me }: { me: MeView }) {
  const { t } = useTranslation("web");
  const signOut = useSignOut();
  const linkMissing = me.minecraftLinkMissing;
  return (
    <BrandedPage>
      <div className="flex flex-col gap-3">
        <h1 className="text-title">
          {t(linkMissing ? "link.title" : "link.noAccessTitle")}
        </h1>
        {linkMissing ? (
          <LinkFlow intro={t("link.description")} />
        ) : (
          <p className="text-text-2">{t("link.noAccess")}</p>
        )}
        <div className="mt-2 flex items-center justify-between gap-3 border-border-subtle border-t pt-4">
          <span className="min-w-0 truncate text-small text-text-2">
            {t("link.signedInAs", { name: me.username })}
          </span>
          <Button icon={LogOut} onClick={signOut}>
            {t("actions.signOut")}
          </Button>
        </div>
      </div>
    </BrandedPage>
  );
}

/**
 * Sends a code to the player in game and links the account once it is typed back (D-0106). The intro says how to begin,
 * so it goes once the code is on its way.
 */
export function LinkFlow({ intro }: { intro: string }) {
  const { t } = useTranslation("web");
  const session = useSession();
  const queries = useQueryClient();
  const [name, setName] = useState("");
  const [code, setCode] = useState("");
  const [sentTo, setSentTo] = useState<string | null>(null);
  const request = useMeRequestMinecraftLink();
  const confirm = useMeConfirmMinecraftLink();

  const required = (value: string) =>
    value.trim() === "" ? t("forms.required") : undefined;
  const send = useCheck({ name: required(name) }, () =>
    request.mutate(
      { data: { playerName: name.trim() } },
      { onSuccess: () => setSentTo(name.trim()) },
    ),
  );
  const link = useCheck({ code: required(code) }, () =>
    confirm.mutate(
      { data: { code: code.trim() } },
      {
        // The next token carries the permissions the link opens (D-0106).
        onSuccess: () => {
          session?.forgetAccessToken();
          void queries.invalidateQueries();
        },
      },
    ),
  );
  const requestError =
    request.error === null
      ? undefined
      : statusOf(request.error) === HttpStatus.NOT_FOUND
        ? t("link.offline", { name: request.variables?.data.playerName })
        : refusalOf(request.error, t);
  // A wrong or expired code answers 400 and is gone (D-0106); anything else is not the code's fault.
  const confirmError =
    confirm.error === null
      ? undefined
      : statusOf(confirm.error) === HttpStatus.BAD_REQUEST
        ? t("link.wrongCode")
        : statusOf(confirm.error) === HttpStatus.CONFLICT
          ? t("link.taken")
          : refusalOf(confirm.error, t);

  return sentTo === null ? (
    <CheckedForm check={send} className="flex flex-col gap-3">
      <p className="text-text-2">{intro}</p>
      <CheckedField
        name="name"
        label={t("fields.playerName")}
        error={requestError}
      >
        {(control) => (
          <Input
            {...control}
            value={name}
            onChange={(event) => setName(event.target.value)}
            autoComplete="off"
          />
        )}
      </CheckedField>
      <Button
        type="submit"
        kind="primary"
        loading={request.isPending}
        className="self-end"
      >
        {t("link.send")}
      </Button>
    </CheckedForm>
  ) : (
    <CheckedForm check={link} className="flex flex-col gap-3">
      <Note tone="info" icon={Link2}>
        {t("link.sent", { name: sentTo })}
      </Note>
      <CheckedField name="code" label={t("link.code")} error={confirmError}>
        {(control) => (
          <Input
            {...control}
            value={code}
            onChange={(event) => setCode(event.target.value)}
            inputMode="numeric"
            autoComplete="one-time-code"
            mono
          />
        )}
      </CheckedField>
      <div className="flex items-center gap-2">
        {/* Always: a code may never show up in the game, or have gone to a mistyped name. */}
        <Button
          kind="ghost"
          icon={RotateCcw}
          onClick={() => {
            setSentTo(null);
            setCode("");
            confirm.reset();
          }}
        >
          {t("link.again")}
        </Button>
        <span className="flex-1" />
        <Button type="submit" kind="primary" loading={confirm.isPending}>
          {t("link.confirm")}
        </Button>
      </div>
    </CheckedForm>
  );
}

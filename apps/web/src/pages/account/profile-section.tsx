import { useMeUnlinkMinecraft } from "@ogcloud/api-client/react";
import {
  Badge,
  Button,
  Card,
  ConfirmDialog,
  CopyField,
  linkLook,
  Segmented,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { Link } from "@tanstack/react-router";
import { Check, KeyRound, Unlink } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { Initials, PlayerHead } from "../../avatar.tsx";
import { DetailRow, Details } from "../../details.tsx";
import { useSend } from "../../errors.ts";
import { PlayerLink } from "../../links.tsx";
import { isOwner, useCan, useMe } from "../../permissions.ts";
import { type ThemeChoice, usePreferences } from "../../preferences.ts";
import {
  actionName,
  areaDescription,
  areaName,
  heldAreas,
} from "../../rights.ts";
import { useSession } from "../../session-context.ts";
import { LinkFlow } from "../../shell/link-required.tsx";

// The head is the Minecraft card's picture, as large as the name beside it is tall with its caption.
const HEAD_SIZE = 56;

/** Who the user is; whoever manages users changes names and emails, and an owner the roles (D-0094). */
export function ProfileCard() {
  const { t } = useTranslation("web");
  const me = useMe();
  const manages = useCan("users:write");
  return (
    <Card
      title={t("account.profile.title")}
      actions={
        manages ? (
          <Link
            to="/users/$userId"
            params={{ userId: me.id }}
            className={linkLook}
          >
            {t("account.profile.edit")}
          </Link>
        ) : undefined
      }
    >
      <div className="flex flex-col gap-4">
        <div className="flex items-center gap-4">
          <Initials name={me.username} className="size-14 text-heading" />
          <div className="flex min-w-0 flex-1 flex-col">
            <span className="truncate text-heading">{me.username}</span>
            <span className="truncate text-text-2">{me.email}</span>
          </div>
          <Badge tone="neutral" icon={KeyRound}>
            {me.roleName}
          </Badge>
        </div>
        <CopyField value={me.id} label={t("account.profile.userId")} />
        {isOwner(me) ? null : (
          <p className="text-small text-text-3">
            {t(
              manages
                ? "account.profile.roleByOwner"
                : "account.profile.byOthers",
            )}
          </p>
        )}
      </div>
    </Card>
  );
}

/** What the user's role lets them do, area by area (D-0092); the role itself is an owner's to change. */
export function AccessCard() {
  const { t } = useTranslation("web");
  const me = useMe();
  const areas = heldAreas(me.permissions);
  return (
    <Card title={t("account.access.title")}>
      <ul className="flex flex-col">
        {areas.map(([area, actions]) => (
          <li
            key={area}
            className="flex items-center gap-4 border-border-subtle border-t py-2.5 first:border-t-0 first:pt-0 last:pb-0"
          >
            <div className="min-w-0 flex-1">
              <div className="font-label">{areaName(area, t)}</div>
              <div className="text-meta text-text-3">
                {areaDescription(area, t)}
              </div>
            </div>
            <div className="flex max-w-1/2 shrink-0 flex-wrap justify-end gap-1.5">
              {actions.map((action) => (
                <Badge key={action} tone="neutral" icon={Check}>
                  {actionName(action, t)}
                </Badge>
              ))}
            </div>
          </li>
        ))}
      </ul>
    </Card>
  );
}

/** The user's Minecraft account: linked through an in-game code, or unlinked again (D-0106). */
export function MinecraftCard() {
  const { t } = useTranslation("web");
  const me = useMe();
  const session = useSession();
  const queries = useQueryClient();
  const [unlinking, setUnlinking] = useState(false);
  const unlink = useMeUnlinkMinecraft();
  const send = useSend(() => unlink.mutateAsync(), {
    done: t("account.minecraft.unlinkDone"),
    onDone: () => {
      // Permissions that depend on the link change with the next token (D-0106).
      session?.forgetAccessToken();
      void queries.invalidateQueries();
    },
  });
  return (
    <Card title={t("account.minecraft.title")}>
      {me.linkedPlayerUuid == null ? (
        <LinkFlow intro={t("account.minecraft.unlinked")} />
      ) : (
        <div className="flex flex-col gap-4">
          <div className="flex items-center gap-4">
            <PlayerHead uuid={me.linkedPlayerUuid} size={HEAD_SIZE} />
            <span className="flex min-w-0 flex-1 flex-col">
              <span className="truncate font-mono text-heading">
                <PlayerLink uuid={me.linkedPlayerUuid}>
                  {me.linkedPlayerName}
                </PlayerLink>
              </span>
              <span className="text-meta text-text-3">
                {t("account.minecraft.linked")}
              </span>
            </span>
            <Button icon={Unlink} onClick={() => setUnlinking(true)}>
              {t("account.minecraft.unlink")}
            </Button>
          </div>
          <CopyField
            value={me.linkedPlayerUuid}
            label={t("account.minecraft.uuid")}
          />
        </div>
      )}
      <ConfirmDialog
        open={unlinking}
        onOpenChange={setUnlinking}
        title={t("account.minecraft.unlinkTitle")}
        description={t("account.minecraft.unlinkDescription")}
        confirmLabel={t("account.minecraft.unlink")}
        onConfirm={() => send(undefined)}
      />
    </Card>
  );
}

/** The theme, remembered on this device; set here only (D-0235). */
export function AppearanceCard() {
  const { t } = useTranslation("web");
  const { preferences, change } = usePreferences();
  return (
    <Card title={t("account.appearance.title")}>
      <div className="flex flex-col gap-3">
        <Details>
          <DetailRow label={t("shell.theme.label")}>
            <Segmented
              label={t("shell.theme.label")}
              options={(["system", "light", "dark"] as const).map((value) => ({
                value,
                label: t(`shell.theme.${value}`),
              }))}
              value={preferences.theme}
              onValueChange={(theme: ThemeChoice) =>
                change({ ...preferences, theme })
              }
            />
          </DetailRow>
        </Details>
        <p className="text-small text-text-3">
          {t("account.appearance.device")}
        </p>
      </div>
    </Card>
  );
}

import type { MeView } from "@ogcloud/api-client";
import { Menu } from "@ogcloud/ui";
import { useNavigate } from "@tanstack/react-router";
import { ChevronsUpDown, Layers, LogOut, UserRound } from "lucide-react";
import { useTranslation } from "react-i18next";
import { Initials } from "../avatar.tsx";
import { demoMode } from "../demo/mode.ts";
import { sitePages } from "../demo/site-pages.ts";
import { useSignOut } from "../session-context.ts";

interface AccountMenuProps {
  me: MeView;
}

export function AccountMenu({ me }: AccountMenuProps) {
  const { t } = useTranslation("web");
  const signOut = useSignOut();
  const navigate = useNavigate();
  const showNetworks = window.ogcloudDesktop?.showNetworks;

  return (
    <Menu
      side="top"
      align="start"
      header={
        <span className="flex flex-col">
          <span className="font-label">{me.username}</span>
          <span className="text-meta text-text-3">{me.email}</span>
        </span>
      }
      groups={[
        ...(showNetworks === undefined
          ? []
          : [
              [
                {
                  label: t("shell.networks"),
                  icon: Layers,
                  onSelect: () => void showNetworks(),
                },
              ],
            ]),
        [
          {
            label: t("nav.account"),
            icon: UserRound,
            onSelect: () => void navigate({ to: "/account" }),
          },
          {
            label: t("actions.signOut"),
            icon: LogOut,
            onSelect: () => void signOut(),
          },
        ],
        ...(demoMode ? [sitePages(t)] : []),
      ]}
      trigger={
        <button
          type="button"
          className="flex w-full cursor-pointer items-center gap-2.5 rounded-control p-1.5 text-left hover:bg-surface"
        >
          <Initials name={me.username} className="size-7.5 text-meta" />
          <span className="flex min-w-0 flex-1 flex-col">
            <span data-skeleton="" className="truncate font-label">
              {me.username}
            </span>
            <span data-skeleton="" className="truncate text-meta text-text-3">
              {me.roleName}
            </span>
          </span>
          <ChevronsUpDown
            aria-hidden="true"
            size={15}
            className="shrink-0 text-text-3"
          />
        </button>
      }
    />
  );
}

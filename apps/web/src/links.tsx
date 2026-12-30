import { cn, linkLook } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { ExternalLink } from "lucide-react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { DOCS } from "./demo/links.ts";
import { useCanOpen } from "./permissions.ts";

/** Mojang's end user licence agreement, which a network's owner accepts before servers start (D-0046). */
const MINECRAFT_EULA_URL = "https://aka.ms/MinecraftEULA";
const OUTSIDE = { target: "_blank", rel: "noreferrer" } as const;

/** The way to read Minecraft's licence, in a tab of its own. */
export function EulaLink({ className }: { className?: string }) {
  const { t } = useTranslation("web");
  return (
    <a
      {...OUTSIDE}
      href={MINECRAFT_EULA_URL}
      className={cn(linkLook, className)}
    >
      {t("actions.readEula")}
      <ExternalLink aria-hidden="true" size={14} />
    </a>
  );
}

/** Another site named in a sentence, opened in a tab of its own. */
export function SiteLink({
  href,
  children,
}: {
  href: string;
  // Set by the text around it, which `Trans` fills in.
  children?: ReactNode;
}) {
  return (
    <a
      {...OUTSIDE}
      href={href}
      className="py-1 text-accent underline-offset-2 hover:underline"
    >
      {children}
    </a>
  );
}

/** A page of OgCloud's documentation named in a sentence, such as "run/troubleshooting/#servers". */
export function DocsLink({
  page,
  children,
}: {
  page: string;
  children?: ReactNode;
}) {
  return <SiteLink href={`${DOCS}/${page}`}>{children}</SiteLink>;
}

/** A record's name that leads to its page; the padding makes the line of text a 24 px target without moving it. */
export const RECORD_LINK = "py-1 font-label hover:underline";

/** Another record named in a row or a sentence: it leads on as well, and leaves the weight to the row's own name. */
export const MENTION_LINK = "py-1 hover:underline";

interface LinkedProps {
  /** Stands in its list's first column, as the name of the row's own record. */
  own?: boolean;
}

const lookOf = (own: boolean) => (own ? RECORD_LINK : MENTION_LINK);

/** A group by name, which leads to its page for those who may open it. */
export function GroupLink({ id, own = false }: LinkedProps & { id: string }) {
  const look = lookOf(own);
  return useCanOpen("/groups") ? (
    <Link to="/groups/$groupId" params={{ groupId: id }} className={look}>
      {id}
    </Link>
  ) : (
    <span className={own ? "font-label" : undefined}>{id}</span>
  );
}

/** A player by name, who leads to their page for those who may open it. */
export function PlayerLink({
  uuid,
  own = false,
  children,
}: LinkedProps & { uuid: string; children: ReactNode }) {
  const look = lookOf(own);
  return useCanOpen("/players") ? (
    <Link to="/players/$playerId" params={{ playerId: uuid }} className={look}>
      {children}
    </Link>
  ) : (
    <span className={own ? "font-label" : undefined}>{children}</span>
  );
}

/** A server or proxy by name, which leads to its page for those who may open it. */
export function ServerLink({
  id,
  own = false,
  children,
}: LinkedProps & { id: string; children: ReactNode }) {
  const look = cn("font-mono text-mono", lookOf(own));
  return useCanOpen("/servers") ? (
    <Link to="/servers/$serverId" params={{ serverId: id }} className={look}>
      {children}
    </Link>
  ) : (
    <span className={cn("font-mono text-mono", own && "font-label")}>
      {children}
    </span>
  );
}

/** A dashboard user by name, who leads to their page for those who may open it. */
export function UserLink({
  id,
  own = false,
  children,
}: LinkedProps & { id: string; children: ReactNode }) {
  const look = lookOf(own);
  return useCanOpen("/users") ? (
    <Link to="/users/$userId" params={{ userId: id }} className={look}>
      {children}
    </Link>
  ) : (
    <span className={own ? "font-label" : undefined}>{children}</span>
  );
}

/** An OAuth client by its id, as large as the text around it; leads to its page for those who may open it. */
export function ClientLink({ id }: { id: string }) {
  return useCanOpen("/clients") ? (
    <Link
      to="/clients/$clientId"
      params={{ clientId: id }}
      className={cn("font-mono", MENTION_LINK)}
    >
      {id}
    </Link>
  ) : (
    <span className="font-mono">{id}</span>
  );
}

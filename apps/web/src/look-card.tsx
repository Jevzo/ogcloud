import { Card, Segmented } from "@ogcloud/ui";
import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import type { Client } from "./texts.ts";

/** Beside a form: what it edits, as the game draws it. */
export function LookCard({ children }: { children: ReactNode }) {
  const { t } = useTranslation("web");
  return <Card title={t("permissions.look.title")}>{children}</Card>;
}

/** In-game previews below the switch between newer and older clients, which they are drawn for (D-0204). */
export function Look({
  switches,
  children,
}: {
  /** What else can be switched, before the clients. */
  switches?: ReactNode;
  children: (client: Client) => ReactNode;
}) {
  const { t } = useTranslation("web");
  const [client, setClient] = useState<Client>("modern");
  return (
    <div className="flex flex-col gap-3">
      <div className="flex flex-wrap gap-2">
        {switches}
        <Segmented
          label={t("permissions.look.client")}
          options={[
            { value: "modern", label: t("permissions.look.modern") },
            { value: "legacy", label: t("permissions.look.legacy") },
          ]}
          value={client}
          onValueChange={setClient}
        />
      </div>
      {children(client)}
    </div>
  );
}

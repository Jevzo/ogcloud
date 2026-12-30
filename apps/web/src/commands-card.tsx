import { Card, CopyField } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";

/** What only somebody who stands there can do, as the in-game commands to copy; each says what it is for. */
export function CommandsCard({
  hint,
  commands,
}: {
  hint: string;
  commands: readonly { label: string; command: string }[];
}) {
  const { t } = useTranslation("web");
  return (
    <Card title={t("commands.title")}>
      <div className="flex flex-col gap-3">
        <p className="text-small text-text-3">{hint}</p>
        {commands.map(({ label, command }) => (
          <CopyField
            key={command}
            label={label}
            value={`/ogcloud ${command}`}
          />
        ))}
      </div>
    </Card>
  );
}

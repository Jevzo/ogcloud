import { CheckedField, Input } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";

interface NameFieldProps {
  value: string;
  onChange: (name: string) => void;
  hint: string;
  problem: string | undefined;
}

/** What this computer calls a network. */
export function NameField({ value, onChange, hint, problem }: NameFieldProps) {
  const { t } = useTranslation("desktop");
  return (
    <CheckedField
      name="name"
      label={t("networks.name")}
      hint={hint}
      error={problem}
    >
      {(control) => (
        <Input
          {...control}
          value={value}
          onChange={(event) => onChange(event.target.value)}
        />
      )}
    </CheckedField>
  );
}

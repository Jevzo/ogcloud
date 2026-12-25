import { Select } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { CheckedField } from "../../check.tsx";

interface GroupSelectFieldProps {
  /** Its name in its dialog's problems. */
  name: string;
  label: string;
  groupIds: readonly string[];
  value: string | undefined;
  onValueChange: (groupId: string) => void;
}

export function GroupSelectField({
  name,
  label,
  groupIds,
  value,
  onValueChange,
}: GroupSelectFieldProps) {
  const { t } = useTranslation("web");
  return (
    <CheckedField name={name} label={label}>
      {(control) => (
        <Select
          {...control}
          options={groupIds.map((id) => ({ value: id, label: id }))}
          value={value}
          onValueChange={onValueChange}
          placeholder={t("servers.request.pickGroup")}
        />
      )}
    </CheckedField>
  );
}

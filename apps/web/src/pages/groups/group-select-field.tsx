import { CheckedField, Select } from "@ogcloud/ui";
import { useGroupChoice } from "./group-ids.ts";

interface GroupSelectFieldProps {
  /** Its name in its dialog's problems. */
  name: string;
  label: string;
  groupIds: readonly string[];
  value: string | undefined;
  onValueChange: (groupId: string) => void;
  /** Why the chosen group does not do, shown at once. */
  error?: string | undefined;
}

/** The choice of a group in a dialog. */
export function GroupSelectField({
  name,
  label,
  groupIds,
  value,
  onValueChange,
  error,
}: GroupSelectFieldProps) {
  const choice = useGroupChoice(groupIds);
  return (
    <CheckedField name={name} label={label} error={error}>
      {(control) => (
        <Select
          {...control}
          {...choice}
          value={value}
          onValueChange={onValueChange}
        />
      )}
    </CheckedField>
  );
}

import { Button, Field, FileButton } from "@ogcloud/ui";
import { ImageUp, Trash2 } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ICON_FILES, iconSource, toServerIcon } from "./server-icon.ts";

interface ServerIconFieldProps {
  /** A PNG in base64, or null for Minecraft's own icon. */
  value: string | null;
  onValueChange: (value: string | null) => void;
  /** For a role that only looks: the icon without the ways to change it. */
  readOnly: boolean;
}

/** The icon beside the network in Minecraft's server list, scaled to its size as it is chosen (D-0291). */
export function ServerIconField({
  value,
  onValueChange,
  readOnly,
}: ServerIconFieldProps) {
  const { t } = useTranslation("web");
  const [refused, setRefused] = useState<string>();
  const source = iconSource(value);
  const pick = (file: File) => {
    toServerIcon(file).then(
      (icon) => {
        setRefused(undefined);
        onValueChange(icon);
      },
      () => setRefused(file.name),
    );
  };
  return (
    <Field
      label={t("network.form.icon")}
      hint={readOnly ? undefined : t("network.form.iconHint")}
      error={
        refused === undefined
          ? undefined
          : t("network.form.iconRefused", { name: refused })
      }
    >
      {(control) => (
        <div className="flex items-center gap-3">
          {source === null ? null : (
            <img
              src={source}
              alt=""
              data-skeleton=""
              className="max-w-none shrink-0 rounded-game border border-border-subtle [image-rendering:pixelated]"
            />
          )}
          {readOnly ? (
            source === null && (
              <span className="text-text-2">{t("network.form.iconNone")}</span>
            )
          ) : (
            <FileButton
              {...control}
              accept={ICON_FILES}
              icon={ImageUp}
              data-skeleton=""
              onPick={pick}
            >
              {source === null
                ? t("network.form.iconChoose")
                : t("network.form.iconChooseOther")}
            </FileButton>
          )}
          {readOnly || source === null ? null : (
            <Button
              kind="ghost"
              icon={Trash2}
              onClick={() => {
                setRefused(undefined);
                onValueChange(null);
              }}
            >
              {t("network.form.iconRemove")}
            </Button>
          )}
        </div>
      )}
    </Field>
  );
}

import { Check, Copy } from "lucide-react";
import { type ReactNode, useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { Button } from "./button.tsx";

const COPIED_FOR_MS = 1500;

/** An identifier or command shown in full below its label, in the mono face, with a copy button. */
export function CopyField({
  value,
  label,
  hint,
  hideLabel = false,
}: {
  value: string;
  label: string;
  hint?: ReactNode;
  /** Where what stands around it names it already. */
  hideLabel?: boolean;
}) {
  const { t } = useTranslation("ui");
  const [outcome, setOutcome] = useState<"copied" | "failed" | null>(null);
  useEffect(() => {
    if (outcome === null) return;
    const timer = setTimeout(() => setOutcome(null), COPIED_FOR_MS);
    return () => clearTimeout(timer);
  }, [outcome]);

  // The clipboard refuses without permission or focus; the tooltip says so instead of failing silently.
  const copy = () => {
    navigator.clipboard.writeText(value).then(
      () => setOutcome("copied"),
      () => setOutcome("failed"),
    );
  };

  const field = (
    <span
      data-skeleton=""
      className="flex min-h-control items-center gap-1 rounded-control border border-border bg-surface-2 py-px pr-px pl-2.5"
    >
      <span className="min-w-0 flex-1 break-all font-mono text-mono text-text-2">
        {value}
      </span>
      <Button
        kind="ghost"
        size="sm"
        icon={outcome === "copied" ? Check : Copy}
        iconOnly
        onClick={copy}
      >
        {outcome === null
          ? t("actions.copy", { label })
          : t(`actions.${outcome}`)}
      </Button>
    </span>
  );
  if (hideLabel) return field;
  return (
    <div className="flex flex-col gap-1.5">
      <span className="font-label">{label}</span>
      {field}
      {hint === undefined ? null : (
        <span className="text-small text-text-3">{hint}</span>
      )}
    </div>
  );
}

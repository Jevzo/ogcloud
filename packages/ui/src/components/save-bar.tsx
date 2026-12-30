import { AnimatePresence } from "motion/react";
import { useLayoutEffect, useRef } from "react";
import { useTranslation } from "react-i18next";
import { exitTween } from "../lib/motion.ts";
import { focusPage } from "../lib/return-focus.ts";
import { ActionBar } from "./action-bar.tsx";
import { Button } from "./button.tsx";

interface SaveBarProps {
  changes: number;
  saving?: boolean;
  onDiscard: () => void;
}

/**
 * Appears while a page has unsaved edits; it sticks to the bottom of the page's content (D-0210). It stands inside the
 * page's form, which its Save sends, as Enter in a field does.
 */
export function SaveBar({ changes, saving = false, onDiscard }: SaveBarProps) {
  const { t } = useTranslation("ui");
  const bar = useRef<HTMLDivElement>(null);
  const shown = changes > 0;
  // While it leaves it can hold no focus any more, which Save or Discard still has.
  useLayoutEffect(() => {
    if (!shown && bar.current?.contains(document.activeElement)) focusPage();
  }, [shown]);
  return (
    <>
      {/* Always there, since screen readers announce only changes to a region they know. */}
      <span role="status" className="sr-only">
        {shown ? t("saveBar.changes", { count: changes }) : null}
      </span>
      <AnimatePresence>
        {shown ? (
          <ActionBar
            ref={bar}
            role="region"
            aria-label={t("saveBar.changes", { count: changes })}
            initial={{ opacity: 0, y: 24 }}
            animate={{ opacity: 1, y: 0 }}
            exit={{ opacity: 0, y: 24, transition: exitTween }}
            className="gap-3 pl-4"
          >
            <span
              aria-hidden="true"
              className="size-2 rounded-full bg-warning"
            />
            <span className="flex-1 font-label">
              {t("saveBar.changes", { count: changes })}
            </span>
            <Button kind="secondary" onClick={onDiscard} disabled={saving}>
              {t("saveBar.discard")}
            </Button>
            <Button kind="primary" type="submit" loading={saving}>
              {t("saveBar.save")}
            </Button>
          </ActionBar>
        ) : null}
      </AnimatePresence>
    </>
  );
}

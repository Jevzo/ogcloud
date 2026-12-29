import { Button, Drawer } from "@ogcloud/ui";
import { ArrowUpRight } from "lucide-react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { Details } from "./details.tsx";

interface RecordDrawerProps {
  /** False slides the drawer out, still showing its record. */
  open: boolean;
  title: ReactNode;
  badges?: ReactNode;
  onClose: () => void;
  /** Goes to the record's own page, which stays its editor (D-0210). */
  onOpenPage: () => void;
  /** Everyday actions before "Open page", which comes last as the primary one. */
  actions?: ReactNode;
  /** What the record looks like, above its facts. */
  picture?: ReactNode;
  /** Detail rows: the record's key facts. */
  children: ReactNode;
}

/** A list row's record beside the list: its key facts, its everyday actions and the way to its page (D-0231). */
export function RecordDrawer({
  open,
  title,
  badges,
  onClose,
  onOpenPage,
  actions,
  picture,
  children,
}: RecordDrawerProps) {
  const { t } = useTranslation("web");
  return (
    <Drawer
      open={open}
      onOpenChange={(next) => (next ? undefined : onClose())}
      title={title}
      badges={badges}
      footer={
        <>
          {actions}
          <Button kind="primary" icon={ArrowUpRight} onClick={onOpenPage}>
            {t("actions.openPage")}
          </Button>
        </>
      }
    >
      {picture}
      <Details>{children}</Details>
    </Drawer>
  );
}

import type { CaseReportView, CaseView } from "@ogcloud/api-client";
import { CaseViewState, CloseCaseRequestOutcome } from "@ogcloud/api-client";
import { Badge, type Tone } from "@ogcloud/ui";
import {
  CircleCheck,
  CircleDashed,
  CircleDot,
  Flag,
  Gavel,
  type LucideIcon,
  MessageSquareOff,
  Puzzle,
  UserRoundCheck,
} from "lucide-react";
import { useTranslation } from "react-i18next";

export type CaseOutcome = CloseCaseRequestOutcome;
export const CASE_OUTCOMES = Object.values(CloseCaseRequestOutcome);

/** Whether somebody still has to take a case, somebody does, or what came of it. */
type Standing = Exclude<CaseViewState, "CLOSED"> | CaseOutcome;

const TINT = {
  neutral: "bg-surface-3 text-text-2",
  warning: "bg-warning-soft text-warning",
  info: "bg-info-soft text-info",
  success: "bg-success-soft text-success",
} satisfies Partial<Record<Tone, string>>;

const LOOK: Record<Standing, { tone: keyof typeof TINT; icon: LucideIcon }> = {
  OPEN: { tone: "warning", icon: CircleDot },
  TAKEN: { tone: "info", icon: UserRoundCheck },
  PUNISHED: { tone: "neutral", icon: Gavel },
  HANDLED: { tone: "success", icon: CircleCheck },
  NOTHING_FOUND: { tone: "neutral", icon: CircleDashed },
};

export function standingOf({
  state,
  outcome,
}: Pick<CaseView, "state" | "outcome">): Standing {
  return state === CaseViewState.CLOSED
    ? (outcome ?? CloseCaseRequestOutcome.HANDLED)
    : state;
}

/** A case's icon on its tint, for a list of events. */
export function caseEventLook(view: CaseView): {
  icon: LucideIcon;
  tint: string;
} {
  const { icon, tone } = LOOK[standingOf(view)];
  return { icon, tint: TINT[tone] };
}

/** Whether a player reported them, a plugin did, or the chat filter punished them. */
export function reportIcon({
  heldBack,
  pluginGroup,
}: CaseReportView): LucideIcon {
  if (heldBack != null) return MessageSquareOff;
  return pluginGroup == null ? Flag : Puzzle;
}

export function CaseBadge({ view }: { view: CaseView }) {
  const { t } = useTranslation("web");
  const standing = standingOf(view);
  return <Badge {...LOOK[standing]}>{t(`cases.standing.${standing}`)}</Badge>;
}

/** What people call a case. */
export const caseName = ({ number }: Pick<CaseView, "number">) => `#${number}`;

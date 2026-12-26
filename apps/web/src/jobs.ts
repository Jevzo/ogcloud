import type { JobView } from "@ogcloud/api-client";

export const TEMPLATE_IMPORT = "template.import";

// The API names kinds as dotted strings (the domain's JobKinds); the catalog cannot use dots in keys.
const LABELS = {
  "group.restart": "groupRestart",
  "group.delete": "groupDelete",
  "network.restart": "networkRestart",
  "forwarding.rotate": "forwardingRotate",
  "bundle.rollout": "bundleRollout",
  [TEMPLATE_IMPORT]: "templateImport",
} as const;

/** The catalog's key for a job's kind, or none for a kind newer than this dashboard. */
export function jobLabel(
  kind: string,
): (typeof LABELS)[keyof typeof LABELS] | undefined {
  return Object.hasOwn(LABELS, kind)
    ? LABELS[kind as keyof typeof LABELS]
    : undefined;
}

export const isActive = (job: JobView): boolean => job.finishedAt == null;

import type { GroupSettings, RuntimeProfileView } from "@ogcloud/api-client";
import type { StandardSchemaV1 } from "@tanstack/react-form";
import type { TFunction } from "i18next";
import type { z } from "zod";
import { contractSchema, countChanges } from "../../form.tsx";
import { memoryQuantity, quantityOf } from "../../quantity.ts";

const PERCENT = 100;
// Thresholds have at most three decimals, one as a percentage (GroupLimits.kt).
const THRESHOLD_STEPS = 1_000;
const ROUNDING_ERROR = 1e-6;
const PLAIN_FLAG = /^-[^'"$`\\]*$/;

/**
 * The contract's schema with the rules that tie a group's values together, which it cannot hold: the API checks the
 * same ones (Group.kt, GroupManagement.kt) and has the last word, on JVM flags too.
 */
export function withGroupRules<T extends { settings: GroupSettings }>(
  schema: z.ZodType,
  t: TFunction<"web">,
  profiles: readonly RuntimeProfileView[],
): StandardSchemaV1<T> {
  return contractSchema<T>(
    schema.superRefine((value, check) => {
      const { settings } = value as T;
      const refuse = (field: string, message: string) =>
        check.addIssue({
          code: "custom",
          path: ["settings", ...field.split(".")],
          message,
        });
      const { scaling, resources } = settings;
      if (scaling.maxInstances < scaling.minOnline) {
        refuse(
          "scaling.maxInstances",
          t("groups.rules.mostServers", { fewest: scaling.minOnline }),
        );
      }
      for (const threshold of [
        "scaleUpThreshold",
        "scaleDownThreshold",
      ] as const) {
        const thousandths = scaling[threshold] * THRESHOLD_STEPS;
        if (Math.abs(thousandths - Math.round(thousandths)) > ROUNDING_ERROR) {
          refuse(`scaling.${threshold}`, t("groups.rules.threshold"));
        }
      }
      if (scaling.scaleDownThreshold >= scaling.scaleUpThreshold) {
        refuse(
          "scaling.scaleDownThreshold",
          t("groups.rules.scaleDown", {
            up: Math.round(scaling.scaleUpThreshold * PERCENT),
          }),
        );
      }
      // One that cannot be read is marked at its own field.
      const above = (request: string, limit: string | null | undefined) => {
        const least = quantityOf(request);
        const most = limit == null ? null : quantityOf(limit);
        return least !== null && most !== null && least > most;
      };
      if (above(resources.memoryRequest, resources.memoryLimit)) {
        refuse("resources.memoryRequest", t("groups.rules.memoryRequest"));
      }
      if (above(resources.cpuRequest, resources.cpuLimit)) {
        refuse("resources.cpuRequest", t("groups.rules.cpuRequest"));
      }
      const profile = profiles.find(({ id }) => id === settings.profileId);
      const minimum = profile?.minimumMemoryBytes;
      if (
        minimum != null &&
        (quantityOf(resources.memoryLimit) ?? minimum) < minimum
      ) {
        refuse(
          "resources.memoryLimit",
          t("groups.rules.memoryMinimum", {
            profile: profile?.name,
            minimum: memoryQuantity(minimum),
          }),
        );
      }
      const flags = settings.jvmFlags
        .split(/\s+/)
        .filter((flag) => flag !== "");
      if (!flags.every((flag) => PLAIN_FLAG.test(flag))) {
        refuse("jvmFlags", t("groups.rules.jvmFlags"));
      }
    }),
  );
}

/** Whether a change reaches only servers that start after it: all but scaling, the drain timeout and maintenance do. */
export function waitsForNewServers(
  before: GroupSettings,
  after: GroupSettings,
): boolean {
  const onStart = ({
    scaling,
    drainTimeoutSeconds: _drained,
    maintenance: _maintained,
    ...started
  }: GroupSettings) => ({
    ...started,
    playersPerServer: scaling.playersPerServer,
  });
  return countChanges(onStart(before), onStart(after)) > 0;
}

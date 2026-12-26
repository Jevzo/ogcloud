import type {
  GroupSettings,
  GroupViewType,
  RuntimeProfileView,
} from "@ogcloud/api-client";
import { keepEdits } from "../../form.tsx";

interface TypeDefaults {
  scaling: GroupSettings["scaling"];
  resources: GroupSettings["resources"];
  platform: RuntimeProfileView["platform"];
}

const SCALE_UP = 0.8;
const SCALE_DOWN = 0.3;
const COOLDOWN_SECONDS = 60;
const DRAIN_SECONDS = 60;
const ONE_SERVER = { minOnline: 1, maxInstances: 1 };

// Starting points only, above every profile's minimum memory (D-0177); the API checks every value like any edit.
const BY_TYPE: Record<GroupViewType, TypeDefaults> = {
  DYNAMIC: {
    scaling: {
      minOnline: 1,
      maxInstances: 10,
      playersPerServer: 50,
      scaleUpThreshold: SCALE_UP,
      scaleDownThreshold: SCALE_DOWN,
      cooldownSeconds: COOLDOWN_SECONDS,
    },
    resources: { memoryRequest: "2Gi", memoryLimit: "2Gi", cpuRequest: "1" },
    platform: "PAPER",
  },
  STATIC: {
    scaling: {
      ...ONE_SERVER,
      playersPerServer: 100,
      scaleUpThreshold: SCALE_UP,
      scaleDownThreshold: SCALE_DOWN,
      cooldownSeconds: COOLDOWN_SECONDS,
    },
    resources: { memoryRequest: "3Gi", memoryLimit: "3Gi", cpuRequest: "2" },
    platform: "PAPER",
  },
  PROXY: {
    scaling: {
      minOnline: 1,
      maxInstances: 3,
      playersPerServer: 500,
      scaleUpThreshold: SCALE_UP,
      scaleDownThreshold: SCALE_DOWN,
      cooldownSeconds: COOLDOWN_SECONDS,
    },
    resources: { memoryRequest: "2Gi", memoryLimit: "2Gi", cpuRequest: "500m" },
    platform: "VELOCITY",
  },
};

/** A new group's settings after its type changed: what still stood at the old type's defaults takes the new one's. */
export function settingsForType(
  settings: GroupSettings,
  from: GroupViewType,
  to: GroupViewType,
  profiles: readonly RuntimeProfileView[],
): GroupSettings {
  const defaults = newGroupSettings(to, profiles);
  const kept = keepEdits(newGroupSettings(from, profiles), settings, defaults);
  return {
    ...kept,
    // Proxies and game servers run different software, and only a STATIC group is one server with a volume.
    profileId:
      from === "PROXY" || to === "PROXY" ? defaults.profileId : kept.profileId,
    // A STATIC group's form shows only the players of these, so nothing else may stay in it unseen.
    scaling:
      to === "STATIC"
        ? {
            ...defaults.scaling,
            playersPerServer: kept.scaling.playersPerServer,
          }
        : kept.scaling,
    storageSize: to === "STATIC" ? (kept.storageSize ?? null) : null,
  };
}

/** The settings a new group of this type starts with, on the first matching runtime profile. */
export function newGroupSettings(
  type: GroupViewType,
  profiles: readonly RuntimeProfileView[],
): GroupSettings {
  const defaults = BY_TYPE[type];
  const profile = profiles.find(
    (candidate) => candidate.platform === defaults.platform,
  );
  return {
    profileId: profile?.id ?? "",
    scaling: defaults.scaling,
    drainTimeoutSeconds: DRAIN_SECONDS,
    maintenance: false,
    resources: { ...defaults.resources, cpuLimit: null },
    jvmFlags: "",
    image: null,
    storageSize: null,
  };
}

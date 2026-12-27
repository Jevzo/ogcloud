import { groupUpdateBodySettingsResourcesMemoryLimitRegExp as QUANTITY } from "@ogcloud/api-client/zod";

// Kubernetes' units, which the API reads the same way (KubernetesQuantity.kt).
const DECIMAL: Record<string, number> = {
  m: -3,
  k: 3,
  M: 6,
  G: 9,
  T: 12,
  P: 15,
  E: 18,
};
const BINARY: Record<string, number> = {
  Ki: 10,
  Mi: 20,
  Gi: 30,
  Ti: 40,
  Pi: 50,
  Ei: 60,
};
export const MIB = 2 ** 20;
export const GIB = 2 ** 30;

/** What a Kubernetes quantity such as "1536Mi", "500m" or "2e9" stands for, or null while it is none. */
export function quantityOf(text: string): number | null {
  const match = QUANTITY.exec(text);
  if (match === null) return null;
  const [, number, unit = "", exponent] = match;
  const binary = BINARY[unit];
  if (binary !== undefined) return Number(number) * 2 ** binary;
  // Read as one number, so that 700m is exactly 0.7.
  return Number(`${number}e${exponent ?? DECIMAL[unit] ?? 0}`);
}

/** Bytes as the quantity a memory field takes, such as "768Mi". */
export function memoryQuantity(bytes: number): string {
  return `${bytes / MIB}Mi`;
}

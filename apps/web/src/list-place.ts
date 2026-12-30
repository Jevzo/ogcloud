import { useEffect } from "react";

/** How far each list was scrolled, by its address: whoever comes back from a record finds the row they left. */
const places = new Map<string, number>();

const address = () => window.location.pathname + window.location.search;

export const listPlace = {
  read: () => places.get(address()) ?? 0,
  keep: (top: number) => void places.set(address(), top),
};

/** Lists start from the top again once somebody has been in another section. */
export function useForgetPlaces(section: string | undefined) {
  useEffect(() => () => places.clear(), [section]);
}

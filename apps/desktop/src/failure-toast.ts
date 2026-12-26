import { useToast } from "@ogcloud/ui";
import { useCallback } from "react";
import { useTranslation } from "react-i18next";
import { refusalOf } from "./refusal.ts";

/** Says what did not go through; it stays until it is dismissed. */
export function useFailureToast(): (error: unknown) => void {
  const { t } = useTranslation("desktop");
  const toast = useToast();
  return useCallback(
    (error: unknown) => {
      console.error("An action failed", error);
      toast({ message: refusalOf(error, t), tone: "danger" });
    },
    [t, toast],
  );
}

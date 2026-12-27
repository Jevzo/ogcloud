import { BrandedPage, Button } from "@ogcloud/ui";
import { CloudOff, List, RotateCw } from "lucide-react";
import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { app } from "./app.ts";
import { refusalOf, technicalOf } from "./refusal.ts";

/** A network's window until its dashboard answers and takes this page's place, or why it does not. */
export function EnteringPage({ name }: { name: string }) {
  const { t } = useTranslation("desktop");
  const [failure, setFailure] = useState<{ error: unknown }>();

  useEffect(() => {
    if (failure !== undefined) return;
    app
      .enterNetwork(window.innerHeight)
      .catch((error: unknown) => setFailure({ error }));
  }, [failure]);

  return (
    <BrandedPage>
      {failure === undefined ? (
        <h1 className="text-title wrap-anywhere" aria-live="polite">
          {t("entering.title", { name })}
        </h1>
      ) : (
        <div role="alert" className="flex flex-col gap-3">
          <CloudOff
            aria-hidden="true"
            size={22}
            strokeWidth={1.5}
            className="text-text-2"
          />
          <h1 className="text-title wrap-anywhere">
            {t("entering.failed", { name })}
          </h1>
          <p className="text-text-2">{refusalOf(failure.error, t)}</p>
          <p className="font-mono text-meta text-text-3 wrap-anywhere">
            {technicalOf(failure.error)}
          </p>
          <div className="flex justify-end gap-2 pt-2">
            <Button icon={List} onClick={() => void app.showNetworks()}>
              {t("entering.networks")}
            </Button>
            <Button
              kind="primary"
              icon={RotateCw}
              onClick={() => setFailure(undefined)}
            >
              {t("entering.retry")}
            </Button>
          </div>
        </div>
      )}
    </BrandedPage>
  );
}

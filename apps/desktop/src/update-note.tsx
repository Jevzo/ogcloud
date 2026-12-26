import { Button, Note } from "@ogcloud/ui";
import { CircleArrowUp, TriangleAlert } from "lucide-react";
import { useTranslation } from "react-i18next";
import { app } from "./app.ts";
import { useFailureToast } from "./failure-toast.ts";
import { useKept } from "./kept.ts";

/** Says that there is a newer version of the app, and puts it in. */
export function UpdateNote() {
  const { t } = useTranslation("desktop");
  const failed = useFailureToast();
  const offer = useKept(app.newerVersion, app.onUpdateChanged);
  if (!offer) return null;
  const { version } = offer;
  const update = () => void app.update().catch(failed);
  if (offer.state === "failed") {
    return (
      <Note
        tone="danger"
        icon={TriangleAlert}
        action={
          <Button size="sm" onClick={update}>
            {t("update.retry")}
          </Button>
        }
      >
        {t("update.failed", { version, reason: offer.reason })}
      </Note>
    );
  }
  const fetching = offer.state === "fetching";
  return (
    <Note
      tone="info"
      icon={CircleArrowUp}
      action={
        <Button size="sm" onClick={update} loading={fetching}>
          {t("update.start")}
        </Button>
      }
    >
      {t(fetching ? "update.fetching" : "update.ready", { version })}
    </Note>
  );
}

import { Button } from "@ogcloud/ui";
import { RotateCw } from "lucide-react";
import { useTranslation } from "react-i18next";
import { messageOf } from "./errors.ts";
import type { Loaded } from "./paged.ts";

export type Paged = Pick<
  Loaded<unknown>,
  "hasMore" | "loadMore" | "loadingMore" | "moreError"
>;

/** Fetches the next page of a long list while there is one, and says why it did not come. */
export function LoadMore({ paged }: { paged: Paged }) {
  const { t } = useTranslation("web");
  if (!paged.hasMore) return null;
  const failed = paged.moreError !== null && !paged.loadingMore;
  return (
    <div className="flex flex-wrap items-center justify-center gap-3 p-3">
      {failed ? (
        <p role="alert" className="text-small text-danger">
          {t("errors.load", { detail: messageOf(paged.moreError, t) })}
        </p>
      ) : null}
      {/* One button for both, so whoever pressed it by keyboard can press it again. */}
      <Button
        size="sm"
        icon={failed ? RotateCw : undefined}
        onClick={paged.loadMore}
        loading={paged.loadingMore}
      >
        {t(failed ? "actions.retry" : "actions.loadMore")}
      </Button>
    </div>
  );
}

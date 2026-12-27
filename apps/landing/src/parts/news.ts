import { useTranslation } from "react-i18next";
import type { News } from "../network/network.ts";

/** The last thing that happened in the network, as a sentence. */
export function useNews(news: News | null): string {
  const { t } = useTranslation("landing");
  if (news === null) return t("network.news.opening");
  const group = t(`network.groups.${news.group}`);
  switch (news.kind) {
    case "starts":
      if (news.reason === "static") return t("network.news.startsStatic");
      return news.reason === "load"
        ? t("network.news.startsLoad", { group })
        : t("network.news.startsFewest", { group });
    case "stops":
      return t("network.news.stops", { group, count: news.servers });
    case "crashed":
      if (news.lost > 0 && news.moved === 0)
        return t("network.news.noLobby", { group, count: news.lost });
      if (news.lost > 0)
        return t("network.news.lost", {
          group,
          moved: news.moved,
          count: news.lost,
        });
      return news.moved === 0
        ? t("network.news.crashedEmpty", { group })
        : t("network.news.crashed", { group, count: news.moved });
  }
}

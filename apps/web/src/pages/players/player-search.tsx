import { useTranslation } from "react-i18next";
import { SearchFilter } from "../../list-page.tsx";

/** Finds a list's entries by the name of their player. */
export function PlayerSearch(filter: {
  value: string;
  onChange: (value: string) => void;
}) {
  const { t } = useTranslation("web");
  return <SearchFilter label={t("players.search")} {...filter} />;
}

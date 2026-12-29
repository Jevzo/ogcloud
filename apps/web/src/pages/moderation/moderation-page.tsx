import { Button, PageHeader, Tabs } from "@ogcloud/ui";
import { useNavigate, useSearch } from "@tanstack/react-router";
import { Plus } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { EditorPage } from "../../editing.tsx";
import { useCan } from "../../permissions.ts";
import { TemplatesTab } from "./templates-tab.tsx";
import { TextsTab } from "./texts-tab.tsx";

type Section = "templates" | "texts";

/** The page's search: a link can open it on the texts. */
export function moderationSearch(search: Record<string, unknown>): {
  section?: "texts";
} {
  return search.section === "texts" ? { section: "texts" } : {};
}

/** What moderators punish by, and what the punished read (D-0364). */
export function ModerationPage() {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const canConfigure = useCan("moderation:configure");
  const { section } = useSearch({ from: "/app/moderation" });
  // Only opens on the tab: writing it back would count as leaving, which unsaved texts question.
  const [tab, setTab] = useState<Section>(section ?? "templates");
  return (
    <EditorPage>
      <PageHeader
        title={t("nav.moderation")}
        actions={
          canConfigure && tab === "templates" ? (
            <Button
              kind="primary"
              icon={Plus}
              onClick={() => void navigate({ to: "/moderation/templates/new" })}
            >
              {t("moderation.templates.create")}
            </Button>
          ) : undefined
        }
      />
      <Tabs
        label={t("nav.moderation")}
        value={tab}
        onValueChange={setTab}
        tabs={[
          {
            value: "templates",
            label: t("moderation.tabs.templates"),
            content: <TemplatesTab />,
          },
          {
            value: "texts",
            label: t("moderation.tabs.texts"),
            content: <TextsTab />,
            keepMounted: true,
          },
        ]}
      />
    </EditorPage>
  );
}

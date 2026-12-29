import { Button, PageHeader, Tabs } from "@ogcloud/ui";
import { useNavigate, useSearch } from "@tanstack/react-router";
import { Plus } from "lucide-react";
import { useTranslation } from "react-i18next";
import { EditorPage } from "../../editing.tsx";
import { useCan } from "../../permissions.ts";
import { ChatRulesTab } from "./chat-rules-tab.tsx";
import { TemplatesTab } from "./templates-tab.tsx";
import { TextsTab } from "./texts-tab.tsx";

const FIRST_SECTION = "templates";
const LINKED_SECTIONS = ["rules", "texts"] as const;
type LinkedSection = (typeof LINKED_SECTIONS)[number];
type Section = typeof FIRST_SECTION | LinkedSection;

/** The page's search: which tab is open, where it is not the first. */
export function moderationSearch(search: Record<string, unknown>): {
  section?: LinkedSection;
} {
  const section = LINKED_SECTIONS.find((name) => name === search.section);
  return section === undefined ? {} : { section };
}

/** What each tab creates, on a page of its own. */
const CREATES = {
  templates: {
    to: "/moderation/templates/new",
    label: "moderation.templates.create",
  },
  rules: { to: "/moderation/rules/new", label: "chatRules.create" },
} as const;

/** What moderators punish by, what nobody may write, and what the punished read (D-0364, D-0366). */
export function ModerationPage() {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const canConfigure = useCan("moderation:configure");
  const { section: tab = FIRST_SECTION } = useSearch({
    from: "/app/moderation",
  });
  const creates = canConfigure && tab !== "texts" ? CREATES[tab] : undefined;
  return (
    <EditorPage>
      <PageHeader
        title={t("nav.moderation")}
        actions={
          creates === undefined ? undefined : (
            <Button
              kind="primary"
              icon={Plus}
              onClick={() => void navigate({ to: creates.to })}
            >
              {t(creates.label)}
            </Button>
          )
        }
      />
      <Tabs<Section>
        label={t("nav.moderation")}
        value={tab}
        onValueChange={(next) =>
          void navigate({
            to: "/moderation",
            search: next === FIRST_SECTION ? {} : { section: next },
            replace: true,
            // Another tab leaves nothing: unsaved texts stay as they are.
            ignoreBlocker: true,
          })
        }
        tabs={[
          {
            value: "templates",
            label: t("moderation.tabs.templates"),
            content: <TemplatesTab />,
          },
          {
            value: "rules",
            label: t("moderation.tabs.rules"),
            content: <ChatRulesTab />,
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

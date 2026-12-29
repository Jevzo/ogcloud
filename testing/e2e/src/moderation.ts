import type { TestContext } from "node:test";
import {
  type Call,
  type ChatRuleSettings,
  chatRuleCreate,
  chatRuleDelete,
  type PunishmentStep,
  type PunishmentView,
  punishmentList,
  punishmentTemplateCreate,
  punishmentTemplateDelete,
} from "@ogcloud/api-client";
import { expectStatus } from "./api.ts";
import { playerName } from "./suite.ts";

/** The player's punishments, the newest first. */
export const punishmentsOf = async (
  api: Call,
  uuid: string,
): Promise<PunishmentView[]> =>
  expectStatus(
    await punishmentList({ playerUuid: uuid }, api),
    200,
    "Listing the punishments",
  ).items;

/** A template for mutes that lasts longer each time, until [t] ends. */
export async function muteTemplate(
  t: TestContext,
  api: Call,
  steps: PunishmentStep[],
): Promise<{ id: string; name: string }> {
  const name = `Noise ${playerName("")}`;
  const { id } = expectStatus(
    await punishmentTemplateCreate(
      { settings: { name, kind: "MUTE", message: null, steps } },
      api,
    ),
    201,
    `Creating the template ${name}`,
  );
  t.after(async () =>
    expectStatus(
      await punishmentTemplateDelete(id, api),
      204,
      `Deleting the template ${name}`,
    ),
  );
  return { id, name };
}

/** A chat rule that holds for the whole network until [t] ends; returns its name. */
export async function chatRule(
  t: TestContext,
  api: Call,
  settings: Partial<ChatRuleSettings> & Pick<ChatRuleSettings, "kind">,
): Promise<string> {
  const name = `Rule ${playerName("")}`;
  const { id } = expectStatus(
    await chatRuleCreate(
      {
        settings: {
          name,
          enabled: true,
          words: [],
          allowedAddresses: [],
          ...settings,
        },
      },
      api,
    ),
    201,
    `Creating the chat rule ${name}`,
  );
  t.after(async () =>
    expectStatus(
      await chatRuleDelete(id, api),
      204,
      `Deleting the chat rule ${name}`,
    ),
  );
  return name;
}

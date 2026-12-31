import {
  type ChatInputCommandInteraction,
  channelMention,
  type GuildMember,
  PermissionFlagsBits,
  type Role,
  roleMention,
  type TextChannel,
} from "discord.js";
import type { SettingsStore } from "../settings.ts";
import { type Desk, found } from "./desk.ts";
import { t } from "./texts.ts";
import { panel } from "./views.ts";

type Right = keyof typeof PermissionFlagsBits &
  (
    | "ViewChannel"
    | "SendMessages"
    | "EmbedLinks"
    | "ReadMessageHistory"
    | "CreatePrivateThreads"
    | "SendMessagesInThreads"
    | "ManageThreads"
  );

const toPost: Right[] = ["ViewChannel", "SendMessages", "EmbedLinks"];
/** The team's posts are read again when a ticket goes on. */
const toUpdate: Right[] = [...toPost, "ReadMessageHistory"];
const forTickets: Right[] = [
  ...toPost,
  "CreatePrivateThreads",
  "SendMessagesInThreads",
  "ManageThreads",
];

/** Stores what an admin chose, once the bot may do everything there that it has to. */
export async function setUp(
  interaction: ChatInputCommandInteraction<"cached">,
  desk: Desk,
  store: SettingsStore,
): Promise<string> {
  const { options, guild } = interaction;
  const supportRole = options.getRole("support-role", true);
  const contributorRole = options.getRole("contributor-role", true);
  const channelOf = async (name: string) =>
    desk.channel(options.getChannel(name, true).id);
  const tickets = await channelOf("tickets");
  const team = await channelOf("team");
  const agreements = await channelOf("agreements");

  const me = await guild.members.fetchMe({ force: true });
  const problems = [
    ...missingRights(tickets, me, forTickets),
    ...missingRights(team, me, toUpdate),
    ...missingRights(agreements, me, toPost),
    ...[team, agreements]
      .filter(isPublic)
      .map((channel) =>
        t("setup.public", { channel: channelMention(channel.id) }),
      ),
    ...roleProblems(contributorRole, me),
  ];
  if (problems.length > 0)
    return [
      t("setup.problems"),
      ...problems.map((problem) => `- ${problem}`),
    ].join("\n");

  const before = await store.settings();
  const message = await tickets.send(panel());
  await store.saveSettings({
    supportRoleId: supportRole.id,
    contributorRoleId: contributorRole.id,
    ticketChannelId: tickets.id,
    teamChannelId: team.id,
    agreementChannelId: agreements.id,
    panelMessageId: message.id,
  });
  // Its button would work as well, but one is enough.
  if (before) {
    const channel = await found(guild.channels.fetch(before.ticketChannelId));
    if (channel?.isTextBased())
      await found(channel.messages.delete(before.panelMessageId));
  }
  return t("setup.done", { channel: channelMention(tickets.id) });
}

const missingRights = (
  channel: TextChannel,
  me: GuildMember,
  needed: Right[],
) =>
  needed
    .filter(
      (right) =>
        !channel.permissionsFor(me).has(PermissionFlagsBits[right], true),
    )
    .map((right) =>
      t("setup.right", {
        right: t(`setup.rights.${right}`),
        channel: channelMention(channel.id),
      }),
    );

const isPublic = (channel: TextChannel) =>
  channel
    .permissionsFor(channel.guild.roles.everyone)
    .has(PermissionFlagsBits.ViewChannel);

const roleProblems = (role: Role, me: GuildMember) => {
  if (!me.permissions.has(PermissionFlagsBits.ManageRoles))
    return [t("setup.manageRoles")];
  return role.editable
    ? []
    : [t("setup.roleAbove", { role: roleMention(role.id) })];
};

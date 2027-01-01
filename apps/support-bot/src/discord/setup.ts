import {
  type ChatInputCommandInteraction,
  channelMention,
  type Guild,
  type GuildMember,
  PermissionFlagsBits,
  type Role,
  roleMention,
  type TextChannel,
} from "discord.js";
import { log } from "../log.ts";
import type { Settings, SettingsStore } from "../settings.ts";
import { type Desk, found } from "./desk.ts";
import { t } from "./texts.ts";
import { panel } from "./views.ts";

type Right = keyof typeof PermissionFlagsBits &
  (
    | "ViewChannel"
    | "SendMessages"
    | "EmbedLinks"
    | "ReadMessageHistory"
    | "MentionEveryone"
    | "CreatePrivateThreads"
    | "SendMessagesInThreads"
    | "ManageThreads"
  );

const toPost: Right[] = ["ViewChannel", "SendMessages", "EmbedLinks"];
/** The team's posts mention the support role, and are read again when a ticket goes on. */
const toTellTeam: Right[] = [
  ...toPost,
  "ReadMessageHistory",
  "MentionEveryone",
];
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
  const changelog = await channelOf("changelog");

  const me = await guild.members.fetchMe({ force: true });
  const problems = [
    ...missingRights(tickets, me, forTickets),
    ...missingRights(team, me, toTellTeam),
    ...missingRights(agreements, me, toPost),
    ...missingRights(changelog, me, toPost),
    ...[team, agreements]
      .filter(isPublic)
      .map((channel) =>
        t("setup.public", { channel: channelMention(channel.id) }),
      ),
    ...[supportRole, contributorRole]
      .filter((role) => role.id === guild.roles.everyone.id)
      .map(() => t("setup.everyone")),
    ...roleProblems([supportRole, contributorRole], me),
    ...(sees(supportRole, team)
      ? []
      : [
          t("setup.unseen", {
            role: roleMention(supportRole.id),
            channel: channelMention(team.id),
          }),
        ]),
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
    changelogChannelId: changelog.id,
    panelMessageId: message.id,
  });
  if (before) await removePanel(guild, before);
  return [
    t("setup.done", { channel: channelMention(tickets.id) }),
    t("setup.changelog", { channel: channelMention(changelog.id) }),
    ...[team, agreements].map(seenBy),
  ].join("\n");
}

/** The button of an earlier setup would work as well, but one is enough; that it stays is no reason to fail. */
async function removePanel(guild: Guild, before: Settings) {
  try {
    const channel = await found(guild.channels.fetch(before.ticketChannelId));
    if (channel?.isTextBased())
      await found(channel.messages.delete(before.panelMessageId));
  } catch (error) {
    log.error("the button of the last setup stays", error);
  }
}

/** Who reads a channel, for the admin to judge: one of the roles may be one that everybody has. */
const seenBy = (channel: TextChannel) => {
  const roles = [...channel.guild.roles.cache.values()]
    .filter((role) => !role.managed && sees(role, channel))
    .sort((a, b) => b.position - a.position)
    .map(({ id }) => roleMention(id));
  const about = { channel: channelMention(channel.id) };
  return roles.length > 0
    ? t("setup.seenBy", { ...about, roles: roles.join(", ") })
    : t("setup.seenByAdmins", about);
};

const sees = (role: Role, channel: TextChannel) =>
  channel.permissionsFor(role).has(PermissionFlagsBits.ViewChannel);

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
  sees(channel.guild.roles.everyone, channel);

const roleProblems = (roles: Role[], me: GuildMember) =>
  me.permissions.has(PermissionFlagsBits.ManageRoles)
    ? roles
        .filter((role) => !role.editable)
        .map((role) => t("setup.roleAbove", { role: roleMention(role.id) }))
    : [t("setup.manageRoles")];

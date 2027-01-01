import {
  ApplicationCommandType,
  ChannelType,
  ContextMenuCommandBuilder,
  PermissionFlagsBits,
  type SlashCommandAttachmentOption,
  SlashCommandBuilder,
  type SlashCommandChannelOption,
  type SlashCommandRoleOption,
  type SlashCommandStringOption,
} from "discord.js";
import { moderatorRight } from "./team.ts";
import { t } from "./texts.ts";

/** Shown in the menu of a message, so a helper can look up what somebody else wrote. */
export const searchMessage = "Search the docs";

const maxQuestion = 2000;

const channel =
  (name: string, description: string) => (option: SlashCommandChannelOption) =>
    option
      .setName(name)
      .setDescription(description)
      .addChannelTypes(ChannelType.GuildText)
      .setRequired(true);

const role =
  (name: string, description: string) => (option: SlashCommandRoleOption) =>
    option.setName(name).setDescription(description).setRequired(true);

/** Everything people can type or click, as Discord wants to know it. */
export const commands = [
  new SlashCommandBuilder()
    .setName("ask")
    .setDescription(t("commands.ask"))
    .addStringOption((option: SlashCommandStringOption) =>
      option
        .setName("question")
        .setDescription(t("commands.askQuestion"))
        .setMaxLength(maxQuestion),
    )
    .addAttachmentOption((option: SlashCommandAttachmentOption) =>
      option.setName("log").setDescription(t("commands.askLog")),
    ),
  new ContextMenuCommandBuilder()
    .setName(searchMessage)
    .setType(ApplicationCommandType.Message),
  new SlashCommandBuilder()
    .setName("ticket")
    .setDescription(t("commands.ticket")),
  new SlashCommandBuilder()
    .setName("close")
    .setDescription(t("commands.close")),
  new SlashCommandBuilder()
    .setName("support")
    .setDescription(t("commands.support"))
    .setDefaultMemberPermissions(moderatorRight)
    .addSubcommand((sub) =>
      sub.setName("on").setDescription(t("commands.supportOn")),
    )
    .addSubcommand((sub) =>
      sub.setName("off").setDescription(t("commands.supportOff")),
    )
    .addSubcommand((sub) =>
      sub.setName("status").setDescription(t("commands.supportStatus")),
    ),
  new SlashCommandBuilder()
    .setName("contribute")
    .setDescription(t("commands.contribute")),
  new SlashCommandBuilder()
    .setName("contributor")
    .setDescription(t("commands.contributor"))
    .addStringOption((option) =>
      option
        .setName("github")
        .setDescription(t("commands.contributorGithub"))
        .setRequired(true),
    ),
  new SlashCommandBuilder()
    .setName("setup")
    .setDescription(t("commands.setup"))
    .setDefaultMemberPermissions(PermissionFlagsBits.Administrator)
    .addRoleOption(role("support-role", t("commands.setupSupport")))
    .addRoleOption(role("contributor-role", t("commands.setupContributor")))
    .addChannelOption(channel("tickets", t("commands.setupTickets")))
    .addChannelOption(channel("team", t("commands.setupTeam")))
    .addChannelOption(channel("agreements", t("commands.setupAgreements")))
    .addChannelOption(channel("changelog", t("commands.setupChangelog"))),
];

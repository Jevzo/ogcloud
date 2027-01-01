import { type GuildMember, PermissionFlagsBits } from "discord.js";

/** What moderators and everybody above them may do on the server, and nobody else. */
export const moderatorRight = PermissionFlagsBits.ModerateMembers;

/** Whether somebody works on tickets: whoever is on duty, and moderators also while they are off. */
export const helps = (member: GuildMember, supportRoleId: string) =>
  member.roles.cache.has(supportRoleId) ||
  member.permissions.has(moderatorRight);

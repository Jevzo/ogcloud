import {
  ChannelType,
  type Client,
  DiscordAPIError,
  EmbedBuilder,
  type Guild,
  type PrivateThreadChannel,
  RESTJSONErrorCodes,
  type TextChannel,
  ThreadAutoArchiveDuration,
  userMention,
} from "discord.js";
import type { Agreement, AgreementDesk } from "../agreement.ts";
import type { ChangelogDesk, Release } from "../changelog.ts";
import type { Settings, SettingsStore } from "../settings.ts";
import type { TeamPost, Ticket, TicketDesk, TicketForm } from "../tickets.ts";
import { helps } from "./team.ts";
import { t } from "./texts.ts";
import {
  agreementPost,
  releasePost,
  teamPost,
  threadName,
  ticketActions,
  ticketState,
  welcome,
} from "./views.ts";

/** Somebody asked for something before an admin ran `/setup`. */
export class NotSetUp extends Error {}

/** Everything the bot does on the server, in the channels and with the roles that `/setup` named. */
export class Desk implements TicketDesk, AgreementDesk, ChangelogDesk {
  private readonly client: Client;
  private readonly guildId: string;
  private readonly store: SettingsStore;

  constructor(client: Client, guildId: string, store: SettingsStore) {
    this.client = client;
    this.guildId = guildId;
    this.store = store;
  }

  async settings(): Promise<Settings> {
    const settings = await this.store.settings();
    if (!settings) throw new NotSetUp("nobody ran /setup yet");
    return settings;
  }

  get guild(): Promise<Guild> {
    return this.client.guilds.fetch(this.guildId);
  }

  async openThread(ticket: Ticket, form: TicketForm): Promise<string> {
    const { ticketChannelId } = await this.settings();
    const channel = await this.channel(ticketChannelId);
    const thread = await channel.threads.create({
      name: threadName(ticket),
      type: ChannelType.PrivateThread,
      // Only the team lets others in, since logs can hold names and addresses.
      invitable: false,
      autoArchiveDuration: ThreadAutoArchiveDuration.OneWeek,
    });
    try {
      await thread.members.add(form.authorId);
      await thread.send(welcome(ticket, form));
    } catch (error) {
      // Nobody but the bot would ever see it.
      await thread.delete();
      throw error;
    }
    return thread.id;
  }

  async isOpen(threadId: string): Promise<boolean> {
    const thread = await this.thread(threadId);
    return thread !== undefined && !thread.locked;
  }

  async tellTeam(ticket: Ticket, form: TicketForm): Promise<TeamPost> {
    const { teamChannelId, supportRoleId } = await this.settings();
    const channel = await this.channel(teamChannelId);
    const message = await channel.send(teamPost(ticket, form, supportRoleId));
    return { channelId: teamChannelId, messageId: message.id };
  }

  async onDuty(): Promise<number> {
    const { supportRoleId } = await this.settings();
    const counts = await (await this.guild).roles.fetchMemberCounts();
    return counts.get(supportRoleId) ?? 0;
  }

  /** Gives somebody the support role, or takes it from them. */
  async setOnDuty(userId: string, onDuty: boolean): Promise<void> {
    const { supportRoleId } = await this.settings();
    const { members } = await this.guild;
    const change = { user: userId, role: supportRoleId };
    await (onDuty ? members.addRole(change) : members.removeRole(change));
  }

  async sayTeamNotTold(threadId: string): Promise<void> {
    await (await this.thread(threadId))?.send(t("tickets.teamNotTold"));
  }

  async sayClosed(threadId: string, userId: string): Promise<void> {
    await (await this.thread(threadId))?.send(
      t("tickets.closedBy", { user: userMention(userId) }),
    );
  }

  async refreshTeamPost(ticket: Ticket): Promise<void> {
    if (!ticket.teamPost) return;
    const { channelId, messageId } = ticket.teamPost;
    const channel = await found((await this.guild).channels.fetch(channelId));
    if (!channel?.isTextBased()) return;
    const message = await found(channel.messages.fetch(messageId));
    const [shown] = message?.embeds ?? [];
    if (!message || !shown) return;
    const view = EmbedBuilder.from(shown);
    view.spliceFields(-1, 1, {
      name: t("tickets.post.state"),
      value: ticketState(ticket),
      inline: true,
    });
    await message.edit({ embeds: [view], components: ticketActions(ticket) });
  }

  async letIn(threadId: string, helperId: string): Promise<void> {
    const thread = await this.thread(threadId);
    // One that lay still for a week takes nobody in before it is opened again.
    if (thread?.archived) await thread.setArchived(false);
    await thread?.members.add(helperId);
  }

  async sayWhoHelps(ticket: Ticket, helperId: string): Promise<void> {
    await (await this.thread(ticket.threadId ?? ""))?.send({
      content: t("tickets.letIn", {
        author: userMention(ticket.authorId),
        helper: userMention(helperId),
      }),
      allowedMentions: { users: [ticket.authorId] },
    });
  }

  async closeThread(threadId: string): Promise<void> {
    await (await this.thread(threadId))?.edit({ locked: true, archived: true });
  }

  async isHelper(userId: string): Promise<boolean> {
    const { supportRoleId } = await this.settings();
    // Asked for each time: the server does not tell the bot when somebody's roles change.
    const member = await found(
      (await this.guild).members.fetch({ user: userId, force: true }),
    );
    return member !== undefined && helps(member, supportRoleId);
  }

  async post(agreement: Agreement): Promise<string> {
    const { agreementChannelId } = await this.settings();
    const channel = await this.channel(agreementChannelId);
    return (await channel.send(agreementPost(agreement))).id;
  }

  async giveRole(discordId: string): Promise<void> {
    const { contributorRoleId } = await this.settings();
    await (await this.guild).members.addRole({
      user: discordId,
      role: contributorRoleId,
    });
  }

  async hasChangelog(): Promise<boolean> {
    return (await this.store.settings())?.changelogChannelId !== undefined;
  }

  async postRelease(release: Release): Promise<void> {
    const { changelogChannelId } = await this.settings();
    if (!changelogChannelId) throw new NotSetUp("the changelog has no channel");
    const channel = await this.channel(changelogChannelId);
    await channel.send({
      ...releasePost(release),
      // Sent again after an answer that got lost, it stays one message.
      nonce: String(release.id),
      enforceNonce: true,
    });
  }

  async channel(id: string): Promise<TextChannel> {
    const channel = await (await this.guild).channels.fetch(id);
    if (channel?.type !== ChannelType.GuildText)
      throw new Error(`${id} is no text channel any more`);
    return channel;
  }

  private async thread(id: string): Promise<PrivateThreadChannel | undefined> {
    const thread = await found(this.client.channels.fetch(id, { force: true }));
    return thread?.type === ChannelType.PrivateThread
      ? (thread as PrivateThreadChannel)
      : undefined;
  }
}

const gone: (string | number)[] = [
  RESTJSONErrorCodes.UnknownChannel,
  RESTJSONErrorCodes.UnknownMessage,
  RESTJSONErrorCodes.UnknownMember,
  RESTJSONErrorCodes.UnknownUser,
];

/** Nothing for what is not there any more; every other failure stays one. */
export async function found<Thing>(
  asked: Promise<Thing>,
): Promise<Thing | undefined> {
  try {
    return await asked;
  } catch (error) {
    if (error instanceof DiscordAPIError && gone.includes(error.code))
      return undefined;
    throw error;
  }
}

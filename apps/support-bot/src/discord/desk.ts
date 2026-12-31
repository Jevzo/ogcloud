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
import type { Agreement, AgreementDesk, AgreementText } from "../agreement.ts";
import type { Settings, SettingsStore } from "../settings.ts";
import type { Ticket, TicketDesk, TicketForm } from "../tickets.ts";
import { t } from "./texts.ts";
import {
  agreementPost,
  teamPost,
  threadName,
  ticketActions,
  ticketState,
  welcome,
} from "./views.ts";

/** Somebody asked for something before an admin ran `/setup`. */
export class NotSetUp extends Error {}

/** Everything the bot does on the server, in the channels and with the roles that `/setup` named. */
export class Desk implements TicketDesk, AgreementDesk {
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

  async tellTeam(
    ticket: Ticket,
    form: TicketForm,
    helpers: string[],
  ): Promise<string> {
    const { teamChannelId } = await this.settings();
    const channel = await this.channel(teamChannelId);
    return (await channel.send(teamPost(ticket, form, helpers))).id;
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
    if (!ticket.teamMessageId) return;
    const { teamChannelId } = await this.settings();
    const messages = (await this.channel(teamChannelId)).messages;
    const message = await found(messages.fetch(ticket.teamMessageId));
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

  async letIn(ticket: Ticket, helperId: string, first: boolean): Promise<void> {
    const thread = await this.thread(ticket.threadId ?? "");
    if (!thread) return;
    if (thread.archived) await thread.setArchived(false);
    await thread.members.add(helperId);
    if (first)
      await thread.send({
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
    return member?.roles.cache.has(supportRoleId) ?? false;
  }

  async post(agreement: Agreement, text: AgreementText): Promise<string> {
    const { agreementChannelId } = await this.settings();
    const channel = await this.channel(agreementChannelId);
    return (await channel.send(agreementPost(agreement, text))).id;
  }

  async giveRole(discordId: string): Promise<void> {
    const { contributorRoleId } = await this.settings();
    await (await this.guild).members.addRole({
      user: discordId,
      role: contributorRoleId,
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

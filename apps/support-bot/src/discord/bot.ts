import {
  type Attachment,
  type ButtonInteraction,
  type ChatInputCommandInteraction,
  channelMention,
  type Interaction,
  type InteractionReplyOptions,
  type MessageContextMenuCommandInteraction,
  MessageFlags,
  type ModalSubmitInteraction,
  messageLink,
  PermissionFlagsBits,
  type RepliableInteraction,
  roleMention,
  userMention,
} from "discord.js";
import { type Contributors, githubName } from "../agreement.ts";
import type { Docs } from "../docs.ts";
import { log } from "../log.ts";
import type { SettingsStore } from "../settings.ts";
import type { Ticket, Tickets } from "../tickets.ts";
import { searchMessage } from "./commands.ts";
import { type Desk, NotSetUp } from "./desk.ts";
import { setUp } from "./setup.ts";
import { t } from "./texts.ts";
import {
  agreementForm,
  agreementOffer,
  answer,
  askForm,
  contributorLine,
  fields,
  ids,
  ticketForm,
  ticketLinks,
  ticketTitle,
} from "./views.ts";

type Command = ChatInputCommandInteraction<"cached">;
type Button = ButtonInteraction<"cached">;
type Form = ModalSubmitInteraction<"cached">;
type Asked = RepliableInteraction<"cached">;

const ephemeral = { flags: MessageFlags.Ephemeral } as const;
/** Enough for the log of a server that crashed, and little to read. */
const maxLogBytes = 1024 * 1024;

/** Answers what people type and click. */
export class Bot {
  private readonly guildId: string;
  private readonly desk: Desk;
  private readonly tickets: Tickets;
  private readonly contributors: Contributors;
  private readonly docs: Docs;
  private readonly store: SettingsStore;

  constructor(
    guildId: string,
    desk: Desk,
    tickets: Tickets,
    contributors: Contributors,
    docs: Docs,
    store: SettingsStore,
  ) {
    this.guildId = guildId;
    this.desk = desk;
    this.tickets = tickets;
    this.contributors = contributors;
    this.docs = docs;
    this.store = store;
  }

  private readonly commands: Record<string, (from: Command) => Promise<void>> =
    {
      ask: (from) => this.ask(from),
      ticket: (from) => this.offerTicket(from),
      close: (from) => this.close(from),
      support: (from) => this.support(from),
      contribute: (from) => this.offerAgreement(from),
      contributor: (from) => this.contributor(from),
      setup: async (from) => {
        await from.deferReply(ephemeral);
        await from.editReply(await setUp(from, this.desk, this.store));
      },
    };

  private readonly buttons: Record<string, (from: Button) => Promise<void>> = {
    [ids.openTicket]: (from) => this.offerTicket(from),
    [ids.closeTicket]: (from) => this.close(from),
    [ids.acceptAgreement]: (from) => from.showModal(agreementForm()),
  };

  private readonly forms: Record<string, (from: Form) => Promise<void>> = {
    [ids.ticketForm]: (from) => this.openTicket(from),
    [ids.agreementForm]: (from) => this.accept(from),
    [ids.askForm]: async (from) => {
      await from.deferReply(ephemeral);
      await this.search(from, from.fields.getTextInputValue(fields.question));
    },
  };

  /** Never fails: whoever asked hears that something went wrong, and the log says what. */
  async handle(interaction: Interaction): Promise<void> {
    if (!interaction.inCachedGuild() || interaction.guildId !== this.guildId)
      return;
    if (!interaction.isRepliable()) return;
    try {
      await this.route(interaction);
    } catch (error) {
      const notSetUp = error instanceof NotSetUp;
      if (!notSetUp)
        log.error("an interaction failed", error, {
          what: nameOf(interaction),
        });
      await tell(
        interaction,
        notSetUp ? t("common.notSetUp") : t("common.failed"),
      ).catch((unsaid) => log.error("nobody was told of that", unsaid));
    }
  }

  private async route(from: Asked): Promise<void> {
    if (from.isChatInputCommand())
      await this.commands[from.commandName]?.(from);
    else if (from.isMessageContextMenuCommand()) {
      if (from.commandName === searchMessage) await this.searchMessage(from);
    } else if (from.isModalSubmit()) await this.forms[from.customId]?.(from);
    else if (from.isButton())
      if (from.customId.startsWith(ids.takeTicket)) await this.take(from);
      else await this.buttons[from.customId]?.(from);
  }

  private async offerTicket(from: Command | Button) {
    // Before the form, or somebody writes it all for nothing.
    await this.desk.settings();
    await from.showModal(ticketForm());
  }

  private async openTicket(from: Form) {
    await from.deferReply(ephemeral);
    const typed = (field: string) =>
      from.fields.getTextInputValue(field).trim();
    const opened = await this.tickets.open({
      authorId: from.user.id,
      subject: typed(fields.subject),
      release: typed(fields.release),
      text: typed(fields.text),
    });
    if (opened.kind === "too-many") {
      const { open } = opened;
      await from.editReply(
        [t("tickets.tooMany", { open: open.length }), ticketLinks(open)].join(
          "\n",
        ),
      );
      return;
    }
    const thread = channelMention(opened.ticket.threadId ?? "");
    await from.editReply(
      [
        t("tickets.opened", { thread }),
        ...(opened.onDuty === 0 ? [t("tickets.nobodyOnDuty")] : []),
      ].join("\n"),
    );
  }

  private async take(from: Button) {
    await from.deferReply(ephemeral);
    if (!(await this.fromHelper(from))) return;
    const id = Number(from.customId.slice(ids.takeTicket.length));
    const taken = await this.tickets.take(id, from.user.id);
    await from.editReply(
      taken
        ? t(`tickets.${taken.how}`, { thread: channelMention(taken.threadId) })
        : t("tickets.closed"),
    );
  }

  private async close(from: Command | Button) {
    await from.deferReply(ephemeral);
    const ticket = await this.tickets.closable(from.channelId, from.user.id);
    if (typeof ticket === "string") {
      await from.editReply(t(`tickets.${ticket}`));
      return;
    }
    await this.desk.sayClosed(from.channelId, from.user.id);
    // Before the end, since an answer would open the thread again.
    await from.editReply(t("tickets.closed"));
    await this.tickets.close(ticket);
  }

  private async support(from: Command) {
    await from.deferReply(ephemeral);
    if (!(await this.fromHelper(from))) return;
    const wanted = from.options.getSubcommand();
    if (wanted !== "status")
      await this.tickets.setOnDuty(from.user.id, wanted === "on");
    const helpers = await this.tickets.helpersOnDuty();
    const said =
      helpers.length > 0
        ? t("duty.who", { helpers: helpers.map(userMention).join(", ") })
        : t("duty.nobody");
    await from.editReply(
      [
        ...(wanted === "on" ? [t("duty.on")] : []),
        ...(wanted === "off" ? [t("duty.off")] : []),
        ...(wanted === "status" ? [said] : []),
        ...(wanted === "off"
          ? []
          : [await this.waiting(await this.tickets.waiting())]),
      ].join("\n"),
    );
  }

  /** The tickets nobody works on, each with its post, whose button leads into it. */
  private async waiting(tickets: Ticket[]): Promise<string> {
    if (tickets.length === 0) return t("duty.nothingWaits");
    const { teamChannelId } = await this.desk.settings();
    return [
      t("duty.waiting"),
      ...tickets.slice(0, 10).map((ticket) => {
        const post =
          ticket.teamMessageId &&
          messageLink(teamChannelId, ticket.teamMessageId, this.guildId);
        return `- ${post || ticketTitle(ticket)}`;
      }),
    ].join("\n");
  }

  private async offerAgreement(from: Command) {
    await from.deferReply(ephemeral);
    await this.desk.settings();
    const before = await this.contributors.acceptedBy(from.user.id);
    await from.editReply(agreementOffer(this.contributors.text, before));
  }

  private async accept(from: Form) {
    await from.deferReply(ephemeral);
    if (!from.fields.getCheckbox(fields.confirm)) {
      await from.editReply(t("agreement.notConfirmed"));
      return;
    }
    const github = from.fields.getTextInputValue(fields.github);
    const realName = from.fields.getTextInputValue(fields.name);
    const accepted = await this.contributors.accept({
      discordId: from.user.id,
      discordName: from.user.username,
      realName,
      github,
    });
    switch (accepted.kind) {
      case "no-such-account":
        await from.editReply(
          t("agreement.noSuchAccount", { github: githubName(github) }),
        );
        break;
      case "taken":
        await from.editReply(
          t("agreement.taken", { github: githubName(github) }),
        );
        break;
      case "accepted":
        await from.editReply(
          accepted.complete
            ? t("agreement.accepted", {
                name: accepted.agreement.realName,
                github: accepted.agreement.githubName,
              })
            : t("agreement.incomplete"),
        );
    }
  }

  private async contributor(from: Command) {
    await from.deferReply(ephemeral);
    // Real names are for those alone who may read the agreements anyway.
    const { agreementChannelId } = await this.desk.settings();
    const agreements = await this.desk.channel(agreementChannelId);
    const may = agreements
      .permissionsFor(from.member)
      .has(PermissionFlagsBits.ViewChannel);
    if (!may) {
      await from.editReply(t("common.teamOnly"));
      return;
    }
    const github = from.options.getString("github", true);
    const agreement = await this.contributors.ofGithubAccount(github);
    await from.editReply(
      agreement
        ? contributorLine(agreement)
        : t("agreement.nobody", { github: githubName(github) }),
    );
  }

  private async ask(from: Command) {
    const question = from.options.getString("question");
    const file = from.options.getAttachment("log");
    if (!question && !file) {
      await from.showModal(askForm());
      return;
    }
    await from.deferReply(ephemeral);
    await this.search(from, question ?? "", file ? [file] : []);
  }

  /** For everybody to see, since it is asked for somebody else. */
  private async searchMessage(
    from: MessageContextMenuCommandInteraction<"cached">,
  ) {
    await from.deferReply();
    const { content, attachments } = from.targetMessage;
    await this.search(from, content, [...attachments.values()]);
  }

  private async search(
    from: Asked,
    question: string,
    files: Attachment[] = [],
  ) {
    const logs: string[] = [];
    for (const file of files) {
      const text = await readLog(file);
      if (text !== undefined) logs.push(text);
      else if (files.length === 1 && !question)
        return void (await from.editReply(t("ask.logTooLarge")));
    }
    const text = [question, ...logs].join("\n").trim();
    if (!text) return void (await from.editReply(t("ask.empty")));
    const hits = this.docs.search(text);
    await from.editReply(
      hits
        ? answer(hits, (path) => this.docs.addressOf(path))
        : t("ask.unread"),
    );
  }

  private async fromHelper(from: Asked): Promise<boolean> {
    const { supportRoleId } = await this.desk.settings();
    if (from.member.roles.cache.has(supportRoleId)) return true;
    await from.editReply(
      t("common.helpersOnly", { role: roleMention(supportRoleId) }),
    );
    return false;
  }
}

/** A file's text; none for one that is too large or holds something else. */
async function readLog(file: Attachment): Promise<string | undefined> {
  const text = /^(?:text\/|application\/json)/.test(file.contentType ?? "");
  const named = /\.(?:log|txt|json|ya?ml)$/i.test(file.name);
  if (file.size > maxLogBytes || !(text || named)) return undefined;
  const answer = await fetch(file.url, { signal: AbortSignal.timeout(20_000) });
  if (!answer.ok) throw new Error(`the file's host answered ${answer.status}`);
  return answer.text();
}

/** An answer only the person sees, whatever they were answered before. */
async function tell(to: Asked, content: string): Promise<void> {
  const reply: InteractionReplyOptions = { content, ...ephemeral };
  if (to.deferred) await to.editReply(content);
  else if (to.replied) await to.followUp(reply);
  else await to.reply(reply);
}

const nameOf = (from: Asked) =>
  from.isCommand() ? from.commandName : from.customId;

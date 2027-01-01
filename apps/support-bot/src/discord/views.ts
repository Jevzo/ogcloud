import { themes } from "@ogcloud/tokens";
import {
  ActionRowBuilder,
  ButtonBuilder,
  ButtonStyle,
  type ColorResolvable,
  channelMention,
  EmbedBuilder,
  hyperlink,
  LabelBuilder,
  ModalBuilder,
  messageLink,
  roleMention,
  TextInputBuilder,
  TextInputStyle,
  TimestampStyles,
  time,
  userMention,
} from "discord.js";
import { type Agreement, type AgreementText, shortHash } from "../agreement.ts";
import { type Release, releaseNotes } from "../changelog.ts";
import { repository } from "../github.ts";
import type { Hit } from "../search.ts";
import type { Ticket, TicketForm } from "../tickets.ts";
import { t } from "./texts.ts";

/** What the buttons and forms are called between Discord and the bot; what they are about may follow, see [idOf]. */
export const ids = {
  openTicket: "ticket-open",
  ticketForm: "ticket-form",
  takeTicket: "ticket-take",
  closeTicket: "ticket-close",
  acceptAgreement: "agreement-open",
  agreementForm: "agreement-form",
  askForm: "ask-form",
} as const;

export const idOf = (action: string, about: string | number) =>
  `${action}/${about}`;

/** The fields of the forms. */
export const fields = {
  subject: "subject",
  release: "release",
  text: "text",
  name: "name",
  github: "github",
  confirm: "confirm",
  question: "question",
} as const;

const agreementSource = `https://github.com/${repository}/blob/main/apps/support-bot/agreement.md`;
const accent = themes.light.colours.accent as ColorResolvable;

/** Discord's own limits. */
const maxDescription = 4096;
const maxThreadName = 100;
const maxFormText = 4000;

const maxSnippet = 600;
const maxAgreements = 5;
const maxWaitingShown = 10;
/** Of a ticket's text, what the team reads before it opens the ticket. */
const maxTeaser = 1000;

const cut = (text: string, length: number) =>
  text.length > length ? `${text.slice(0, length - 1)}…` : text;

/** As many whole lines as fit. */
const cutLines = (text: string, length: number) => {
  if (text.length <= length) return text;
  const end = text.lastIndexOf("\n", length - 2);
  return end > 0 ? `${text.slice(0, end)}\n…` : cut(text, length);
};

/** What somebody typed. A link's text and target are kept apart by nothing visible, so that no link hides where it leads. */
const typed = (text: string, length: number) =>
  cut(text.replaceAll("](", "]\u200b("), length);

const day = (date: Date) => time(date, TimestampStyles.LongDate);
const embed = () => new EmbedBuilder().setColor(accent);
const buttons = (...all: ButtonBuilder[]) =>
  new ActionRowBuilder<ButtonBuilder>().addComponents(all);

const openTicketButton = () =>
  new ButtonBuilder()
    .setCustomId(ids.openTicket)
    .setLabel(t("tickets.button"))
    .setStyle(ButtonStyle.Primary);

export const ticketTitle = ({ id, subject }: Ticket) => `#${id} ${subject}`;
export const threadName = (ticket: Ticket) =>
  cut(ticketTitle(ticket), maxThreadName);

/** Stands in the ticket channel for good. */
export const panel = () => ({
  embeds: [
    embed()
      .setTitle(t("tickets.panel.title"))
      .setDescription(t("tickets.panel.text")),
  ],
  components: [buttons(openTicketButton())],
});

export const ticketForm = () =>
  new ModalBuilder()
    .setCustomId(ids.ticketForm)
    .setTitle(t("tickets.form.title"))
    .addLabelComponents(
      new LabelBuilder()
        .setLabel(t("tickets.form.subject"))
        .setTextInputComponent(
          new TextInputBuilder()
            .setCustomId(fields.subject)
            .setStyle(TextInputStyle.Short)
            .setMaxLength(80),
        ),
      new LabelBuilder()
        .setLabel(t("tickets.form.release"))
        .setDescription(t("tickets.form.releaseHint"))
        .setTextInputComponent(
          new TextInputBuilder()
            .setCustomId(fields.release)
            .setStyle(TextInputStyle.Short)
            .setMaxLength(40)
            .setRequired(false),
        ),
      new LabelBuilder()
        .setLabel(t("tickets.form.text"))
        .setDescription(t("tickets.form.textHint"))
        .setTextInputComponent(
          new TextInputBuilder()
            .setCustomId(fields.text)
            .setStyle(TextInputStyle.Paragraph)
            .setMaxLength(maxFormText),
        ),
    );

const ticketEmbed = (ticket: Ticket, form: TicketForm, length: number) => {
  const view = embed()
    .setTitle(typed(ticketTitle(ticket), 256))
    .setDescription(typed(form.text, length) || null)
    .addFields({
      name: t("tickets.post.from"),
      value: userMention(form.authorId),
      inline: true,
    });
  return form.release
    ? view.addFields({
        name: t("tickets.post.release"),
        value: typed(form.release, 100),
        inline: true,
      })
    : view;
};

/** The first message of a ticket's thread. Its mention also lets the author in. */
export const welcome = (ticket: Ticket, form: TicketForm) => ({
  content: t("tickets.welcome", { author: userMention(form.authorId) }),
  allowedMentions: { users: [form.authorId] },
  embeds: [ticketEmbed(ticket, form, maxDescription)],
  components: [
    buttons(
      new ButtonBuilder()
        .setCustomId(ids.closeTicket)
        .setLabel(t("tickets.close"))
        .setStyle(ButtonStyle.Secondary),
    ),
  ],
});

/** What tells the team. It mentions the role of everybody on duty. */
export const teamPost = (
  ticket: Ticket,
  form: TicketForm,
  supportRoleId: string,
) => ({
  content: roleMention(supportRoleId),
  allowedMentions: { roles: [supportRoleId] },
  embeds: [
    ticketEmbed(ticket, form, maxTeaser).addFields({
      name: t("tickets.post.state"),
      value: ticketState(ticket),
      inline: true,
    }),
  ],
  components: ticketActions(ticket),
});

export const ticketState = ({ closed, takenBy }: Ticket) => {
  if (closed) return t("tickets.post.closed");
  return takenBy
    ? t("tickets.post.helps", { helper: userMention(takenBy) })
    : t("tickets.post.waits");
};

export const ticketActions = ({ id, closed, takenBy }: Ticket) =>
  closed
    ? []
    : [
        buttons(
          new ButtonBuilder()
            .setCustomId(idOf(ids.takeTicket, id))
            .setLabel(takenBy ? t("tickets.join") : t("tickets.take"))
            .setStyle(takenBy ? ButtonStyle.Secondary : ButtonStyle.Primary),
        ),
      ];

export const ticketLinks = (tickets: Ticket[]) =>
  tickets
    .filter(({ threadId }) => threadId !== undefined)
    .map(({ threadId = "" }) => `- ${channelMention(threadId)}`)
    .join("\n");

/** The tickets nobody works on, each with its post, whose button leads into it. */
export const waitingTickets = (tickets: Ticket[], guildId: string) => {
  if (tickets.length === 0) return t("duty.nothingWaits");
  const more = tickets.length - maxWaitingShown;
  return [
    t("duty.waiting"),
    ...tickets.slice(0, maxWaitingShown).map((ticket) => {
      const { channelId, messageId } = ticket.teamPost ?? {};
      const title = `- ${typed(ticketTitle(ticket), 80)}`;
      // The title too: moderators who are off may not see the team's channel.
      return channelId && messageId
        ? `${title} ${messageLink(channelId, messageId, guildId)}`
        : title;
    }),
    ...(more > 0 ? [t("duty.more", { more })] : []),
  ].join("\n");
};

export const agreementOffer = (
  { text, sha256 }: AgreementText,
  before: Agreement | undefined,
) => ({
  embeds: [embed().setDescription(text)],
  components: [
    buttons(
      new ButtonBuilder()
        .setCustomId(idOf(ids.acceptAgreement, shortHash(sha256)))
        .setLabel(before ? t("agreement.acceptAgain") : t("agreement.accept"))
        .setStyle(before ? ButtonStyle.Secondary : ButtonStyle.Primary),
      new ButtonBuilder()
        .setURL(agreementSource)
        .setLabel(t("agreement.source"))
        .setStyle(ButtonStyle.Link),
    ),
  ],
  ...(before && {
    content: t("agreement.before", {
      id: before.id,
      date: day(before.acceptedAt),
      github: before.githubName,
    }),
  }),
});

/** [shown] is the short hash of the text that stood above the button. */
export const agreementForm = (shown: string) =>
  new ModalBuilder()
    .setCustomId(idOf(ids.agreementForm, shown))
    .setTitle(t("agreement.form.title"))
    .addLabelComponents(
      new LabelBuilder()
        .setLabel(t("agreement.form.name"))
        .setDescription(t("agreement.form.nameHint"))
        .setTextInputComponent(
          new TextInputBuilder()
            .setCustomId(fields.name)
            .setStyle(TextInputStyle.Short)
            .setMinLength(3)
            .setMaxLength(100),
        ),
      new LabelBuilder()
        .setLabel(t("agreement.form.github"))
        .setDescription(t("agreement.form.githubHint"))
        .setTextInputComponent(
          new TextInputBuilder()
            .setCustomId(fields.github)
            .setStyle(TextInputStyle.Short)
            .setMaxLength(100),
        ),
      new LabelBuilder()
        .setLabel(t("agreement.form.confirm"))
        .setCheckboxComponent((box) => box.setCustomId(fields.confirm)),
    );

export const agreementPost = (agreement: Agreement) => ({
  embeds: [
    embed()
      .setTitle(t("agreement.post.title", { id: agreement.id }))
      .addFields(
        {
          name: t("agreement.post.name"),
          value: typed(agreement.realName, 200),
        },
        {
          name: t("agreement.post.discord"),
          value: `${userMention(agreement.discordId)} · ${agreement.discordName} · ${agreement.discordId}`,
        },
        {
          name: t("agreement.post.github"),
          value: `${hyperlink(agreement.githubName, `https://github.com/${agreement.githubName}`)} · ${agreement.githubId}`,
        },
        {
          name: t("agreement.post.text"),
          value: t("agreement.post.textValue", {
            version: agreement.version,
            hash: shortHash(agreement.textSha256),
          }),
        },
        {
          name: t("agreement.post.date"),
          value: time(agreement.acceptedAt, TimestampStyles.LongDateShortTime),
        },
      ),
  ],
});

/** All who agreed under one account at GitHub, each with the number that a pull request of theirs names. */
export const contributorsOf = (agreements: Agreement[]) =>
  [
    t("agreement.found", { github: agreements[0]?.githubName }),
    ...agreements.slice(0, maxAgreements).map((agreement) =>
      t("agreement.someone", {
        id: agreement.id,
        name: typed(agreement.realName, 200),
        discord: userMention(agreement.discordId),
        version: agreement.version,
        date: day(agreement.acceptedAt),
      }),
    ),
  ].join("\n");

export const releasePost = (release: Release) => ({
  embeds: [
    embed()
      .setTitle(t("changelog.title", { version: release.version }))
      .setURL(release.address)
      .setDescription(
        cutLines(releaseNotes(release.notes), maxDescription) || null,
      ),
  ],
  components: [
    buttons(
      new ButtonBuilder()
        .setURL(release.address)
        .setLabel(t("changelog.source"))
        .setStyle(ButtonStyle.Link),
    ),
  ],
});

export const askForm = () =>
  new ModalBuilder()
    .setCustomId(ids.askForm)
    .setTitle(t("ask.form.title"))
    .addLabelComponents(
      new LabelBuilder()
        .setLabel(t("ask.form.question"))
        .setDescription(t("ask.form.questionHint"))
        .setTextInputComponent(
          new TextInputBuilder()
            .setCustomId(fields.question)
            .setStyle(TextInputStyle.Paragraph)
            .setMaxLength(maxFormText),
        ),
    );

/** The sections that fit a question, each with its address, or that there are none. */
export const answer = (
  hits: Hit[],
  addressOf: (path: string) => string,
  note?: string,
) => {
  const text = hits
    .map(({ path, page, heading, snippets }) => {
      const title = heading ? `${page} › ${heading}` : page;
      return [
        `**${hyperlink(title, addressOf(path))}**`,
        ...snippets.map((snippet) => `- ${cut(snippet, maxSnippet)}`),
      ].join("\n");
    })
    .join("\n\n");
  const content = [
    ...(note ? [note] : []),
    ...(hits.length > 0 ? [] : [t("ask.nothing")]),
  ];
  return {
    ...(content.length > 0 && { content: content.join("\n") }),
    ...(hits.length > 0 && {
      embeds: [
        embed()
          .setTitle(t("ask.title"))
          .setDescription(cut(text, maxDescription)),
      ],
    }),
    components: [
      buttons(
        openTicketButton().setStyle(ButtonStyle.Secondary),
        new ButtonBuilder()
          .setURL(addressOf("/"))
          .setLabel(t("ask.allDocs"))
          .setStyle(ButtonStyle.Link),
      ),
    ],
  };
};

import type {
  ModerationSettingsFields,
  ModerationSettingsView,
  PlayerNoteView,
  PunishmentChoiceView,
  PunishmentTemplateSettings,
  PunishmentTemplateView,
  PunishmentView,
  PunishRequest,
  SecondAccountView,
} from "@ogcloud/api-client";
import { HttpStatus } from "../http.ts";
import * as first from "../mocks/moderation.ts";
import { iso } from "../timing.ts";
import { gone, Refusal, taken } from "./refusal.ts";

const SECOND_MS = 1_000;
const { mira: MIRA } = first.MODERATORS;

type Lasting = "MUTE" | "BAN";
interface Player {
  readonly uuid: string;
  readonly name: string;
  readonly online: boolean;
}

/** The demo's punishments, templates and notes, by the rules of the API (`Punishments.kt`). */
export class Moderation {
  readonly #now: () => number;
  readonly #newId: () => string;
  #punishments = structuredClone(first.punishments);
  #templates = structuredClone(first.punishmentTemplates);
  #notes = structuredClone(first.playerNotes);
  #settings = first.moderationSettings;

  constructor(now: () => number, newId: () => string) {
    this.#now = now;
    this.#newId = newId;
  }

  settings = (): ModerationSettingsView => this.#settings;

  updateSettings(settings: ModerationSettingsFields): ModerationSettingsView {
    this.#settings = { settings, version: this.#settings.version + 1 };
    return this.#settings;
  }

  /** The newest first; whatever ended meanwhile no longer runs. */
  punishments(query = new URLSearchParams()): PunishmentView[] {
    const now = this.#now();
    this.#punishments = this.#punishments.map((punishment) =>
      punishment.running &&
      punishment.endsAt != null &&
      Date.parse(punishment.endsAt) <= now
        ? { ...punishment, running: false }
        : punishment,
    );
    return first.punishmentsBy(this.#punishments, query);
  }

  punishment(id: string): PunishmentView {
    return (
      this.punishments().find((punishment) => punishment.id === id) ??
      gone("punishment")
    );
  }

  isBanned(uuid: string): boolean {
    return this.punishments().some(
      ({ playerUuid, kind, running }) =>
        playerUuid === uuid && kind === "BAN" && running,
    );
  }

  choices(uuid: string): PunishmentChoiceView[] {
    return first.choicesFor(uuid, this.#templates, this.punishments());
  }

  /** For [caseId], when the visitor works on one about them. */
  punish(
    player: Player,
    request: PunishRequest,
    caseId: string | null,
  ): PunishmentView {
    const { kind, reason, step, seconds, templateId } = this.#given(
      player,
      request,
    );
    if (kind === "KICK" && !player.online)
      throw new Refusal(HttpStatus.CONFLICT, `${player.name} is not online`);
    const now = this.#now();
    const punishment: PunishmentView = {
      id: this.#newId(),
      number: Math.max(...this.#punishments.map(({ number }) => number)) + 1,
      playerUuid: player.uuid,
      playerName: player.name,
      kind,
      reason,
      templateId,
      step,
      issuedAt: iso(now),
      issuedBy: MIRA,
      endsAt: seconds === null ? null : iso(now + seconds * SECOND_MS),
      liftedAt: null,
      liftedBy: null,
      running: kind !== "KICK",
      caseId,
    };
    this.#punishments.unshift(punishment);
    return punishment;
  }

  /** Once a case is deleted, nothing was given for it. */
  forgetCase(id: string): void {
    this.#punishments = this.#punishments.map((punishment) =>
      punishment.caseId === id ? { ...punishment, caseId: null } : punishment,
    );
  }

  lift(uuid: string, kind: Lasting): void {
    const running = this.punishments().filter(
      (one) => one.playerUuid === uuid && one.kind === kind && one.running,
    );
    if (running.length === 0)
      throw new Refusal(HttpStatus.CONFLICT, "There is nothing left to lift");
    for (const punishment of running)
      this.#replace({
        ...punishment,
        running: false,
        liftedAt: iso(this.#now()),
        liftedBy: MIRA,
      });
  }

  shorten(id: string, endsAt: string): PunishmentView {
    const punishment = this.punishment(id);
    if (!punishment.running)
      throw new Refusal(HttpStatus.CONFLICT, "It has ended already");
    return this.#replace({ ...punishment, endsAt });
  }

  templates = (): PunishmentTemplateView[] =>
    this.#templates.toSorted((a, b) =>
      a.settings.name.localeCompare(b.settings.name),
    );

  template(id: string): PunishmentTemplateView {
    return (
      this.#templates.find((template) => template.id === id) ?? gone("template")
    );
  }

  createTemplate(settings: PunishmentTemplateSettings): PunishmentTemplateView {
    this.#checkName(settings);
    const template = { id: this.#newId(), settings, version: 0 };
    this.#templates.push(template);
    return template;
  }

  updateTemplate(
    id: string,
    settings: PunishmentTemplateSettings,
  ): PunishmentTemplateView {
    const { version } = this.template(id);
    this.#checkName(settings, id);
    const changed = { id, settings, version: version + 1 };
    this.#templates = this.#templates.map((template) =>
      template.id === id ? changed : template,
    );
    return changed;
  }

  deleteTemplate(id: string): void {
    this.template(id);
    this.#templates = this.#templates.filter((template) => template.id !== id);
  }

  secondAccounts = (uuid: string): SecondAccountView[] =>
    first.secondAccountsOf(uuid, this.punishments());

  notes = (uuid: string): PlayerNoteView[] =>
    this.#notes.filter(({ playerUuid }) => playerUuid === uuid);

  addNote(uuid: string, text: string): PlayerNoteView {
    const note = {
      id: this.#newId(),
      playerUuid: uuid,
      text,
      writtenBy: MIRA,
      writtenAt: iso(this.#now()),
    };
    this.#notes.unshift(note);
    return note;
  }

  deleteNote(id: string): void {
    this.#notes = this.#notes.filter((note) => note.id !== id);
  }

  /** What a request comes to: the template's step for this player, or the moderator's own words. */
  #given({ uuid, name }: Player, { templateId, custom }: PunishRequest) {
    if (custom != null)
      return {
        kind: custom.kind,
        reason: custom.reason,
        step: null,
        seconds: custom.durationSeconds ?? null,
        templateId: null,
      };
    const choice =
      this.choices(uuid).find((one) => one.templateId === templateId) ??
      gone("template");
    if (choice.running)
      throw new Refusal(
        HttpStatus.CONFLICT,
        `${choice.name} still runs for ${name}`,
      );
    return {
      kind: choice.kind,
      reason: choice.name,
      step: choice.step,
      seconds: choice.durationSeconds ?? null,
      templateId: choice.templateId,
    };
  }

  #checkName({ name }: PunishmentTemplateSettings, own?: string): void {
    const wanted = name.toLowerCase();
    if (
      this.#templates.some(
        ({ id, settings }) =>
          id !== own && settings.name.toLowerCase() === wanted,
      )
    )
      taken("Template", name);
  }

  #replace(punishment: PunishmentView): PunishmentView {
    this.#punishments = this.#punishments.map((one) =>
      one.id === punishment.id ? punishment : one,
    );
    return punishment;
  }
}

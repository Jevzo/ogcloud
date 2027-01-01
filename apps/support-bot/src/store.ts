import type { Pool, PoolClient, QueryResultRow } from "pg";
import type {
  Agreement,
  AgreementStore,
  AgreementText,
  NewAgreement,
} from "./agreement.ts";
import type { ChangelogStore } from "./changelog.ts";
import { migrations } from "./schema.ts";
import type { Settings, SettingsStore } from "./settings.ts";
import type { TeamPost, Ticket, TicketForm, TicketStore } from "./tickets.ts";

interface TicketRow {
  id: number;
  author_id: string;
  subject: string;
  thread_id: string | null;
  team_channel_id: string | null;
  team_message_id: string | null;
  taken_by: string | null;
  opened_at: Date;
  closed_at: Date | null;
}

interface AgreementRow {
  id: number;
  discord_id: string;
  discord_name: string;
  real_name: string;
  /** The driver gives a bigint as text; GitHub's ids are far from what a number cannot hold. */
  github_id: string;
  github_name: string;
  version: number;
  text_sha256: string;
  accepted_at: Date;
  message_id: string | null;
}

/** Any number, as long as every start of the bot takes the same. */
const migrationLock = 384;

/** What the bot remembers, in a PostgreSQL of its own (D-0384). */
export class PostgresStore
  implements TicketStore, AgreementStore, SettingsStore, ChangelogStore
{
  private readonly pool: Pool;

  constructor(pool: Pool) {
    this.pool = pool;
  }

  async migrate(): Promise<void> {
    await this.inTransaction(async (client) => {
      await client.query("select pg_advisory_xact_lock($1)", [migrationLock]);
      await client.query(
        "create table if not exists migrations (step integer primary key)",
      );
      const { rows } = await client.query<{ done: number }>(
        "select count(*)::integer as done from migrations",
      );
      const done = rows[0]?.done ?? 0;
      for (const [step, sql] of migrations.entries()) {
        if (step < done) continue;
        await client.query(sql);
        await client.query("insert into migrations (step) values ($1)", [step]);
      }
    });
  }

  async settings(): Promise<Settings | undefined> {
    const row = await this.first<Record<string, string | null>>(
      "select * from settings",
    );
    if (!row) return undefined;
    const of = (column: string) => row[column] ?? "";
    return {
      supportRoleId: of("support_role_id"),
      contributorRoleId: of("contributor_role_id"),
      ticketChannelId: of("ticket_channel_id"),
      teamChannelId: of("team_channel_id"),
      agreementChannelId: of("agreement_channel_id"),
      changelogChannelId: row.changelog_channel_id ?? undefined,
      panelMessageId: of("panel_message_id"),
    };
  }

  async saveSettings(settings: Settings): Promise<void> {
    await this.inTransaction(async (client) => {
      await client.query("delete from settings");
      await client.query(
        `insert into settings (support_role_id, contributor_role_id, ticket_channel_id, team_channel_id,
           agreement_channel_id, changelog_channel_id, panel_message_id) values ($1, $2, $3, $4, $5, $6, $7)`,
        [
          settings.supportRoleId,
          settings.contributorRoleId,
          settings.ticketChannelId,
          settings.teamChannelId,
          settings.agreementChannelId,
          settings.changelogChannelId,
          settings.panelMessageId,
        ],
      );
    });
  }

  async postedUntil(): Promise<Date | undefined> {
    const row = await this.first<{ posted_until: Date }>(
      "select posted_until from changelog",
    );
    return row?.posted_until;
  }

  async setPostedUntil(time: Date): Promise<void> {
    await this.pool.query(
      `insert into changelog (posted_until) values ($1)
       on conflict (only_row) do update set posted_until = excluded.posted_until`,
      [time],
    );
  }

  async add(form: TicketForm, openedAt: Date): Promise<Ticket> {
    return this.one(
      ticketOf,
      "insert into tickets (author_id, subject, opened_at) values ($1, $2, $3) returning *",
      [form.authorId, form.subject, openedAt],
    );
  }

  async remove(id: number): Promise<void> {
    await this.pool.query("delete from tickets where id = $1", [id]);
  }

  async find(id: number): Promise<Ticket | undefined> {
    const row = await this.first<TicketRow>(
      "select * from tickets where id = $1",
      [id],
    );
    return row && ticketOf(row);
  }

  async ofThread(threadId: string): Promise<Ticket | undefined> {
    const row = await this.first<TicketRow>(
      "select * from tickets where thread_id = $1",
      [threadId],
    );
    return row && ticketOf(row);
  }

  async openOnes(authorId?: string): Promise<Ticket[]> {
    const { rows } = await this.pool.query<TicketRow>(
      `select * from tickets where closed_at is null and ($1::text is null or author_id = $1)
       order by opened_at, id`,
      [authorId ?? null],
    );
    return rows.map(ticketOf);
  }

  async setThread(id: number, threadId: string): Promise<void> {
    await this.pool.query("update tickets set thread_id = $2 where id = $1", [
      id,
      threadId,
    ]);
  }

  async setTeamPost(
    id: number,
    { channelId, messageId }: TeamPost,
  ): Promise<void> {
    await this.pool.query(
      "update tickets set team_channel_id = $2, team_message_id = $3 where id = $1",
      [id, channelId, messageId],
    );
  }

  async take(id: number, helperId: string): Promise<boolean> {
    const { rowCount } = await this.pool.query(
      "update tickets set taken_by = $2 where id = $1 and taken_by is null and closed_at is null",
      [id, helperId],
    );
    return rowCount === 1;
  }

  async close(id: number, closedAt: Date): Promise<void> {
    await this.pool.query(
      "update tickets set closed_at = coalesce(closed_at, $2) where id = $1",
      [id, closedAt],
    );
  }

  /** Closed tickets say who asked for help and when; their threads stay on the server (D-0043). */
  async forgetClosedBefore(time: Date): Promise<void> {
    await this.pool.query("delete from tickets where closed_at < $1", [time]);
  }

  async save(given: NewAgreement, text: AgreementText): Promise<Agreement> {
    return this.inTransaction(async (client) => {
      await client.query(
        "insert into agreement_texts (sha256, version, text) values ($1, $2, $3) on conflict do nothing",
        [text.sha256, text.version, text.text],
      );
      const { rows } = await client.query<AgreementRow>(
        `insert into agreements (discord_id, discord_name, real_name, github_id, github_name, text_sha256, accepted_at)
         values ($1, $2, $3, $4, $5, $6, $7) returning *, $8::integer as version`,
        [
          given.discordId,
          given.discordName,
          given.realName,
          given.githubId,
          given.githubName,
          text.sha256,
          given.acceptedAt,
          text.version,
        ],
      );
      return agreementOf(only(rows));
    });
  }

  async posted(id: number, messageId: string): Promise<void> {
    await this.pool.query(
      "update agreements set message_id = $2 where id = $1",
      [id, messageId],
    );
  }

  async ofDiscordUser(discordId: string): Promise<Agreement | undefined> {
    return (await this.agreements("discord_id = $1", discordId))[0];
  }

  async ofGithubUser(githubId: number): Promise<Agreement[]> {
    return this.agreements("github_id = $1", githubId);
  }

  private async agreements(
    condition: string,
    value: string | number,
  ): Promise<Agreement[]> {
    const { rows } = await this.pool.query<AgreementRow>(
      `select agreements.*, version from agreements join agreement_texts on text_sha256 = sha256
       where ${condition} order by id desc`,
      [value],
    );
    return rows.map(agreementOf);
  }

  private async first<Row extends QueryResultRow>(
    sql: string,
    values: unknown[] = [],
  ): Promise<Row | undefined> {
    return (await this.pool.query<Row>(sql, values)).rows[0];
  }

  private async one<Row extends QueryResultRow, Found>(
    read: (row: Row) => Found,
    sql: string,
    values: unknown[],
  ): Promise<Found> {
    return read(only((await this.pool.query<Row>(sql, values)).rows));
  }

  private async inTransaction<Result>(
    work: (client: PoolClient) => Promise<Result>,
  ): Promise<Result> {
    const client = await this.pool.connect();
    try {
      await client.query("begin");
      const result = await work(client);
      await client.query("commit");
      client.release();
      return result;
    } catch (error) {
      // Closed rather than rolled back, which a broken connection could not do.
      client.release(true);
      throw error;
    }
  }
}

function only<Row>(rows: Row[]): Row {
  const [row] = rows;
  if (row === undefined) throw new Error("the database answered without a row");
  return row;
}

const ticketOf = (row: TicketRow): Ticket => ({
  id: row.id,
  authorId: row.author_id,
  subject: row.subject,
  threadId: row.thread_id ?? undefined,
  teamPost:
    row.team_channel_id && row.team_message_id
      ? { channelId: row.team_channel_id, messageId: row.team_message_id }
      : undefined,
  takenBy: row.taken_by ?? undefined,
  openedAt: row.opened_at,
  closed: row.closed_at !== null,
});

const agreementOf = (row: AgreementRow): Agreement => ({
  id: row.id,
  discordId: row.discord_id,
  discordName: row.discord_name,
  realName: row.real_name,
  githubId: Number(row.github_id),
  githubName: row.github_name,
  version: row.version,
  textSha256: row.text_sha256,
  acceptedAt: row.accepted_at,
  messageId: row.message_id ?? undefined,
});

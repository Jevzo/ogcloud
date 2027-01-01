/** The database's steps, each applied once and in this order. Never change one that ran: add another. */
export const migrations = [
  `
  create table settings (
    only_row boolean primary key default true check (only_row),
    support_role_id text not null,
    contributor_role_id text not null,
    ticket_channel_id text not null,
    team_channel_id text not null,
    agreement_channel_id text not null,
    panel_message_id text not null
  );
  create table helpers_on_duty (user_id text primary key);
  create table tickets (
    id integer generated always as identity primary key,
    author_id text not null,
    subject text not null,
    thread_id text unique,
    team_channel_id text,
    team_message_id text,
    taken_by text,
    opened_at timestamptz not null,
    closed_at timestamptz
  );
  create table agreement_texts (
    sha256 text primary key,
    version integer not null,
    text text not null
  );
  create table agreements (
    id integer generated always as identity primary key,
    discord_id text not null,
    discord_name text not null,
    real_name text not null,
    github_id bigint not null,
    github_name text not null,
    text_sha256 text not null references agreement_texts,
    accepted_at timestamptz not null,
    message_id text
  );
  create index on agreements (discord_id);
  create index on agreements (github_id);
  `,
  `
  drop table helpers_on_duty;
  alter table settings add column changelog_channel_id text;
  create table changelog (
    only_row boolean primary key default true check (only_row),
    posted_until timestamptz not null
  );
  `,
];

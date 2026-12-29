-- Reports and the cases they become (D-0363).

alter table network_settings
    -- A start, to be changed on the dashboard; players read them in this order.
    add column report_reasons text[] not null
        default '{Cheating,Insults,Spam,Advertising,Griefing,"Inappropriate name or skin"}';

-- A moderator may want no new reports in their chat.
alter table players add column report_notices_off boolean not null default false;

create table cases (
    id               uuid primary key,
    -- What people call it: #12.
    number           bigint generated always as identity unique,
    player_uuid      uuid        not null references players (uuid) on delete cascade,
    opened_at        timestamptz not null,
    -- Who works on it, as audit entries name people; the name beside it goes when that person is erased.
    taken_by         text,
    taken_by_name    text,
    -- The account they play with, which makes them the same person in game and at the dashboard.
    taken_by_player  uuid,
    taken_at         timestamptz,
    -- When they were last on the network or at the dashboard.
    holder_seen_at   timestamptz,
    closed_at        timestamptz,
    closed_by        text,
    closed_by_name   text,
    outcome          text check (outcome in ('PUNISHED', 'HANDLED', 'NOTHING_FOUND')),
    version          bigint      not null default 0,
    check ((closed_at is null) = (outcome is null)),
    check (closed_at is null or taken_by is null)
);

-- Whoever reports the same player meanwhile joins that case.
create unique index cases_not_closed on cases (player_uuid) where closed_at is null;
create index cases_of_player on cases (player_uuid, id);
create index cases_taken on cases (taken_by) where taken_by is not null;

create table case_reports (
    id              uuid primary key,
    case_id         uuid        not null references cases (id) on delete cascade,
    reporter_uuid   uuid references players (uuid) on delete set null,
    reason          text        not null,
    reported_at     timestamptz not null,
    -- Where the reported player was then, whose chat belongs to the case.
    server_id       uuid,
    -- When the controller added what was written around it (D-0365), the last time a minute after the report.
    chat_added_at   timestamptz,
    -- When the reporter heard what became of it.
    told_at         timestamptz,
    unique (case_id, reporter_uuid, reason)
);

create index case_reports_of_reporter on case_reports (reporter_uuid, reported_at);
create index case_reports_without_chat on case_reports (reported_at)
    where chat_added_at is null or chat_added_at - reported_at < interval '1 minute';

create table case_chat (
    -- The line's own, so two reports of one case add it once.
    id              uuid        not null,
    case_id         uuid        not null references cases (id) on delete cascade,
    server_name     text        not null,
    player_uuid     uuid        not null references players (uuid) on delete cascade,
    -- A private message; its recipient is null once they were erased.
    private         boolean     not null,
    recipient_uuid  uuid references players (uuid) on delete set null,
    text            text        not null,
    said_at         timestamptz not null,
    primary key (case_id, id)
);

create index case_chat_of_player on case_chat (player_uuid);
create index case_chat_to_player on case_chat (recipient_uuid) where recipient_uuid is not null;

create table case_comments (
    id               uuid primary key,
    case_id          uuid        not null references cases (id) on delete cascade,
    text             text        not null,
    written_at       timestamptz not null,
    written_by       text        not null,
    written_by_name  text
);

create index case_comments_of_case on case_comments (case_id, id);
create index case_comments_written_by on case_comments (written_by);

alter table punishments add column case_id uuid references cases (id) on delete set null;
create index punishments_of_case on punishments (case_id) where case_id is not null;

-- Mutes, kicks and bans (D-0364), and how players are told of them.

create table punishment_templates (
    id          uuid primary key,
    -- Also the reason players read.
    name        text        not null,
    kind        text        not null check (kind in ('MUTE', 'KICK', 'BAN')),
    -- Null uses the network's text for the kind.
    message     text,
    -- A JSON array: how many seconds it lasts the first time, the second and so on, null for one that never ends.
    steps       jsonb       not null,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now(),
    version     bigint      not null default 0
);

-- Moderators name them in commands, in whatever case.
create unique index punishment_templates_name on punishment_templates (lower(name));

create table punishments (
    id              uuid primary key,
    -- What people call it: #1042.
    number          bigint generated always as identity (start with 1000) unique,
    -- No reference: a running ban outlives the erasure of its player (D-0365).
    player_uuid     uuid        not null,
    kind            text        not null check (kind in ('MUTE', 'KICK', 'BAN')),
    reason          text        not null,
    template_id     uuid references punishment_templates (id) on delete set null,
    -- Which time it was with that template, from 1.
    step            integer,
    issued_at       timestamptz not null,
    -- As audit entries name people, e.g. 'user:0192...'; the name beside it goes when that person is erased.
    issued_by       text        not null,
    issued_by_name  text,
    -- Null never ends, and for kicks.
    ends_at         timestamptz,
    lifted_at       timestamptz,
    lifted_by       text,
    lifted_by_name  text,
    -- Set once its player was erased: from then on it may go.
    erased_until    timestamptz
);

create index punishments_of_player on punishments (player_uuid, id);
create index punishments_in_force on punishments (player_uuid) where lifted_at is null and kind <> 'KICK';
create index punishments_erased on punishments (erased_until) where erased_until is not null;
create index punishments_issued_by on punishments (issued_by);

alter table network_settings
    add column time_zone       text   not null default 'UTC',
    add column date_format     text   not null default 'YEAR_MONTH_DAY',
    add column mute_message    text   not null default
        E'<red>You cannot write: <white>{reason}\n<gray>Until <white>{until}<gray>, time left: <white>{left}',
    add column kick_message    text   not null default '<red>You were kicked: <white>{reason}',
    add column ban_message     text   not null default
        E'<red><bold>You are banned from this network</bold>\n\n<gray>Reason: <white>{reason}\n<gray>Until: <white>{until}\n<gray>Time left: <white>{left}\n\n<dark_gray>#{id}',
    add column permanent_text  text   not null default 'permanent',
    -- What plugins usually call theirs for private messages.
    add column muted_commands  text[] not null default '{r,reply,whisper,pm,dm,mail}';

-- A start, to be changed on the dashboard.
insert into punishment_templates (id, name, kind, steps) values
    (uuidv7(), 'Cheating', 'BAN', '[2592000, null]'),
    (uuidv7(), 'Insults', 'MUTE', '[86400, 604800, 2592000]'),
    (uuidv7(), 'Spam', 'MUTE', '[3600, 86400, 604800]'),
    (uuidv7(), 'Advertising', 'MUTE', '[604800, 2592000, null]'),
    (uuidv7(), 'Griefing', 'BAN', '[259200, 1209600, null]');

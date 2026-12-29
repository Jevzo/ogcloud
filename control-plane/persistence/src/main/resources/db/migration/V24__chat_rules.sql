-- What nobody may write, and what it costs whoever keeps trying (D-0366).
create table chat_rules (
    id                   uuid primary key,
    -- Also what the cases it opens are about.
    name                 text        not null,
    enabled              boolean     not null,
    kind                 text        not null check (kind in ('WORDS', 'LINKS', 'REPEATS', 'CAPITALS')),
    -- What its kind needs: {"words": [...]}, {"allowed": [...]}, {"seconds": 30} or {"percent": 70, "letters": 8}.
    settings             jsonb       not null,
    -- Whoever is held back this often in this time is punished by the template; a rule without one only holds back.
    template_id          uuid references punishment_templates (id) on delete set null,
    hits                 integer,
    hits_within_seconds  integer,
    created_at           timestamptz not null default now(),
    updated_at           timestamptz not null default now(),
    version              bigint      not null default 0,
    check (template_id is null or (hits is not null and hits_within_seconds is not null))
);

create unique index chat_rules_name on chat_rules (lower(name));

-- The message for which a rule punished, in place of a player who reported it.
alter table case_reports add column held_back text;

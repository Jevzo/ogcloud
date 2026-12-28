-- What moderators tell each other about players (D-0363); a player's erasure takes them along.

create table player_notes (
    id               uuid primary key,
    player_uuid      uuid        not null references players (uuid) on delete cascade,
    text             text        not null,
    written_at       timestamptz not null,
    -- As audit entries name people; the name beside it goes when that person is erased.
    written_by       text        not null,
    written_by_name  text
);

create index player_notes_of_player on player_notes (player_uuid, id);
create index player_notes_written_by on player_notes (written_by);

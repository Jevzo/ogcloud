-- Where players join from (D-0365): a hash of the address under a key from Infisical, never the address itself.
create table player_addresses (
    player_uuid  uuid        not null references players (uuid) on delete cascade,
    fingerprint  bytea       not null,
    -- The last time from there.
    joined_at    timestamptz not null,
    primary key (player_uuid, fingerprint)
);

create index player_addresses_shared on player_addresses (fingerprint);
create index player_addresses_age on player_addresses (joined_at);

-- What players were called before, since an erasure has to find them in what was written then (D-0049).
create table player_former_names (
    player_uuid  uuid        not null references players (uuid) on delete cascade,
    name         text        not null,
    used_until   timestamptz not null,
    primary key (player_uuid, name)
);

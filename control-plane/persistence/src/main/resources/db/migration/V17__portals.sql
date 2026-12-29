-- Portals that move players to a group; the servers of group_id draw them, the world's blocks stay as they are (D-0361).
create table portals (
    id                uuid primary key,
    group_id          text        not null references groups (id) on delete cascade,
    name              text        not null,
    kind              text        not null check (kind in ('NETHER_X', 'NETHER_Z', 'END')),
    world             text        not null,
    -- The lowest coordinates of what the shape fills.
    x                 integer     not null,
    y                 integer     not null,
    z                 integer     not null,
    -- One line per row: '#' for a block of portal, '.' for none.
    shape             text        not null,
    target_group_id   text        not null,
    -- Null uses the network's.
    routing_strategy  text,
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now(),
    version           bigint      not null default 0
);

-- Admins name portals in game, in whatever case.
create unique index portals_name on portals (group_id, lower(name));

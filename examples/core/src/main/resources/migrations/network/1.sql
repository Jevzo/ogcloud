-- Everybody who ever was on the network, with their coins and what they switched off.
CREATE TABLE players (
    id              uuid PRIMARY KEY,
    name            text        NOT NULL,
    first_seen      timestamptz NOT NULL,
    seen_at         timestamptz NOT NULL,
    playtime_ms     bigint      NOT NULL DEFAULT 0,
    coins           bigint      NOT NULL DEFAULT 0 CHECK (coins >= 0),
    friend_requests boolean     NOT NULL DEFAULT true,
    friend_messages boolean     NOT NULL DEFAULT true,
    friend_jumps    boolean     NOT NULL DEFAULT true,
    proxy_id        text,
    server_id       text,
    hidden          boolean     NOT NULL DEFAULT false
);
CREATE INDEX players_name ON players (lower(name));

-- A proxy says every minute who is on it. One that dies signs nobody off, so its word is good for three.
CREATE FUNCTION present(player players, at timestamptz) RETURNS boolean LANGUAGE sql STABLE
    RETURN player.proxy_id IS NOT NULL AND player.seen_at > at - interval '3 minutes';

-- What others get to know: nothing of a moderator who hides.
CREATE FUNCTION online(player players, at timestamptz) RETURNS boolean LANGUAGE sql STABLE
    RETURN present(player, at) AND NOT player.hidden;

-- Two rows for each friendship, one from either side.
CREATE TABLE friendships (
    player uuid        NOT NULL REFERENCES players ON DELETE CASCADE,
    friend uuid        NOT NULL REFERENCES players ON DELETE CASCADE,
    since  timestamptz NOT NULL,
    PRIMARY KEY (player, friend),
    CHECK (player <> friend)
);
CREATE INDEX friendships_friend ON friendships (friend);

CREATE TABLE friend_requests (
    sender   uuid        NOT NULL REFERENCES players ON DELETE CASCADE,
    receiver uuid        NOT NULL REFERENCES players ON DELETE CASCADE,
    sent_at  timestamptz NOT NULL,
    PRIMARY KEY (sender, receiver),
    CHECK (sender <> receiver)
);
CREATE INDEX friend_requests_receiver ON friend_requests (receiver);

CREATE TABLE parties (
    id         uuid PRIMARY KEY,
    owner      uuid        NOT NULL UNIQUE REFERENCES players ON DELETE CASCADE,
    -- Only a public party has one.
    code       text UNIQUE,
    created_at timestamptz NOT NULL
);

CREATE TABLE party_members (
    player uuid PRIMARY KEY REFERENCES players ON DELETE CASCADE,
    party  uuid   NOT NULL REFERENCES parties ON DELETE CASCADE,
    -- Who came first takes over first.
    place  bigint NOT NULL GENERATED ALWAYS AS IDENTITY
);
CREATE INDEX party_members_party ON party_members (party);

CREATE TABLE party_invitations (
    party   uuid        NOT NULL REFERENCES parties ON DELETE CASCADE,
    player  uuid        NOT NULL REFERENCES players ON DELETE CASCADE,
    sent_at timestamptz NOT NULL,
    PRIMARY KEY (party, player)
);
CREATE INDEX party_invitations_player ON party_invitations (player);

-- Whoever was kicked comes back by an invitation only, not by the code.
CREATE TABLE party_kicks (
    party  uuid NOT NULL REFERENCES parties ON DELETE CASCADE,
    player uuid NOT NULL REFERENCES players ON DELETE CASCADE,
    PRIMARY KEY (party, player)
);
CREATE INDEX party_kicks_player ON party_kicks (player);

CREATE TABLE stat_modes (
    id    text PRIMARY KEY,
    title text NOT NULL
);

CREATE TABLE stat_names (
    mode     text NOT NULL REFERENCES stat_modes ON DELETE CASCADE,
    stat     text NOT NULL,
    title    text NOT NULL,
    -- The first one, 0, decides the leaderboard.
    position int  NOT NULL,
    PRIMARY KEY (mode, stat)
);

-- period is 'all' or a month such as '2027-01'.
CREATE TABLE stats (
    mode   text   NOT NULL REFERENCES stat_modes ON DELETE CASCADE,
    period text   NOT NULL,
    stat   text   NOT NULL,
    player uuid   NOT NULL REFERENCES players ON DELETE CASCADE,
    value  bigint NOT NULL,
    PRIMARY KEY (mode, period, stat, player)
);
CREATE INDEX stats_board ON stats (mode, period, stat, value DESC);
CREATE INDEX stats_player ON stats (player);

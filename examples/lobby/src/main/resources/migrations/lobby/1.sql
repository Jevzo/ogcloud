-- What a player chose in the lobby, and the rewards they took.
CREATE TABLE lobby_players (
    player     uuid PRIMARY KEY REFERENCES players ON DELETE CASCADE,
    shown      text    NOT NULL DEFAULT 'EVERYBODY',
    snow       boolean NOT NULL DEFAULT true,
    daily_at   timestamptz,
    -- How many days in a row they came for it.
    streak     int     NOT NULL DEFAULT 0,
    monthly_at timestamptz
);

CREATE TABLE cosmetics_owned (
    player   uuid NOT NULL REFERENCES players ON DELETE CASCADE,
    cosmetic text NOT NULL,
    PRIMARY KEY (player, cosmetic)
);

-- One of each kind at a time.
CREATE TABLE cosmetics_worn (
    player   uuid NOT NULL REFERENCES players ON DELETE CASCADE,
    kind     text NOT NULL,
    cosmetic text NOT NULL,
    PRIMARY KEY (player, kind)
);

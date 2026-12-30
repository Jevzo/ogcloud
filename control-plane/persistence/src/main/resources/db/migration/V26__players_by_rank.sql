-- Who holds a rank is listed in the order of the players' ids (D-0377).
create index players_by_rank on players (permission_group_id, uuid);

-- The group whose server's plugin reported the player, in place of a player who did (D-0364).
alter table case_reports add column plugin_group text;

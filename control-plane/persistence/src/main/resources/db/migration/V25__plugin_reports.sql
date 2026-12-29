-- The group whose server's plugin reported the player, in place of a player who did (D-0364).
alter table case_reports add column plugin_group text;

-- Such a report joins the case once, however often the plugin repeats it.
create unique index case_reports_of_plugins on case_reports (case_id, plugin_group, reason) where plugin_group is not null;

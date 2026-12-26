-- A group's scaling log is read by id, newest first; the old index sorted it by time, which no query asks for.
drop index scaling_log_group;
create index scaling_log_group on scaling_log (group_id, id desc);

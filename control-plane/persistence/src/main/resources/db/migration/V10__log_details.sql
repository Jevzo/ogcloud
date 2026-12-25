-- Nothing ever filled them; what an audit entry holds beyond its target is in its metadata (D-0330).
alter table audit_log drop column summary;
alter table scaling_log drop column details;

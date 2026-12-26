-- Nothing ever filled them, and since 2.0.0-alpha.13 no statement names them (D-0333).
alter table audit_log drop column summary;
alter table scaling_log drop column details;

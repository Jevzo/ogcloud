-- Running STATIC servers are saved without anybody asking (D-0323).
alter table template_versions drop constraint template_versions_source_check;
alter table template_versions
    add constraint template_versions_source_check check (source in ('UPLOAD', 'PUSH', 'BACKGROUND', 'IMPORT'));

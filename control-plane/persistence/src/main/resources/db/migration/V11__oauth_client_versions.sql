-- A save names the version it was made from, as everywhere else (D-0069, D-0331).
alter table oauth2_registered_client add column version bigint not null default 0;

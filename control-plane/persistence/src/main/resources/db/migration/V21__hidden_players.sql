-- Moderators may hide from everybody but the team, until they show themselves again (D-0363).
alter table players add column hidden boolean not null default false;

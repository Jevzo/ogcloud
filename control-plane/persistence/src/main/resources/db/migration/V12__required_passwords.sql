-- Every account has a password: nothing ever made one that signs in with passkeys only.
alter table web_users alter column password_hash set not null;

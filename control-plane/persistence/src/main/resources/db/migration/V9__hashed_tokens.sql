-- The API stores access and refresh tokens as hashes from here on (D-0329); logins go on.
update oauth2_authorization
set access_token_value = 'sha256:' || encode(sha256(convert_to(access_token_value, 'UTF8')), 'hex')
where access_token_value is not null;

update oauth2_authorization
set refresh_token_value = 'sha256:' || encode(sha256(convert_to(refresh_token_value, 'UTF8')), 'hex')
where refresh_token_value is not null;

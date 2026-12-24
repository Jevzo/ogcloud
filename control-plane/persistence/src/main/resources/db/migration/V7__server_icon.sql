-- The icon Minecraft's server list shows: a 64 x 64 PNG in base64, or null for Minecraft's own (D-0291).
alter table network_settings add column server_icon text;

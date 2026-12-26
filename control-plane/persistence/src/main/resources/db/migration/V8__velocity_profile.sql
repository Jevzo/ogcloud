-- The proxies' runtime profile no longer names Velocity's version (D-0338). Its bundle is stored anew under the new id.
update groups set profile_id = 'velocity' where profile_id = 'velocity-4.3.0';
delete from runtime_artifacts where profile_id = 'velocity-4.3.0';

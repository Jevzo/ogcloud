-- The proxies' runtime profile no longer names Velocity's version (D-0338). Its bundle is stored anew under the new id.
-- With a new version, so that a page opened before does not save the old id back (D-0069).
update groups set profile_id = 'velocity', version = version + 1 where profile_id = 'velocity-4.3.0';
delete from runtime_artifacts where profile_id = 'velocity-4.3.0';

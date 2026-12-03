-- Earlier devices have no verified credential version and lose their trusted status.
ALTER TABLE known_devices ADD COLUMN session_version integer;
CREATE INDEX ix_known_devices_expires_at ON known_devices (expires_at);

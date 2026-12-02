-- Browsers that finished a sign-in. A run of wrong passwords for an account blocks it for others for a while, but not on
-- these, so nobody can keep a person out of their own account (OWASP "device cookies"). Only a hash of the cookie is kept.
CREATE TABLE known_devices (
    token_hash varchar(64) PRIMARY KEY,
    user_id    uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL
);
CREATE INDEX ix_known_devices_user ON known_devices (user_id, created_at);

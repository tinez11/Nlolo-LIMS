-- Recovery links (2026-12-01, ticket 08 of our own sign-in): after the /reset page's texted code is right, the person
-- is handed a link to choose a new password. It works once, for 15 minutes. Only a hash of it is kept, so the table
-- can't be used to reset anyone; a used or expired link stays until swept, as a record.
CREATE TABLE login.recovery_link (
    token_hash  VARCHAR(64) PRIMARY KEY,           -- SHA-256 of the link's secret, hex
    account_id  UUID NOT NULL REFERENCES login.account (account_id) ON DELETE CASCADE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ NOT NULL,
    used_at     TIMESTAMPTZ
);
CREATE INDEX idx_recovery_link_account ON login.recovery_link (account_id);

GRANT SELECT, INSERT, UPDATE, DELETE ON login.recovery_link TO app_role;

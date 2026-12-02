-- Password history (2026-12-01, approved with our own sign-in): a new password may not be any of the person's last 3.
-- Every password a login is given is recorded, by the person or by an administrator, so a temporary password counts
-- too. Only the hashes are kept, never the passwords.
CREATE TABLE login.password_history (
    account_id     UUID NOT NULL REFERENCES login.account (account_id) ON DELETE CASCADE,
    password_hash  VARCHAR(200) NOT NULL,
    set_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_password_history_account ON login.password_history (account_id, set_at DESC);

GRANT SELECT, INSERT, DELETE ON login.password_history TO app_role;

-- The sign-in record (2026-12-01, ticket 05 of our own sign-in): every attempt and every password event, kept for the
-- lockout and for looking back later (a staff screen comes after go-live). The username is kept as it was typed, so a
-- made-up username is recorded -- and locks -- exactly as a real one does; account_id is set only when it matched one.
CREATE TABLE login.sign_in_event (
    event_id    BIGSERIAL PRIMARY KEY,
    username    VARCHAR(200) NOT NULL,
    account_id  UUID,
    kind        VARCHAR(30) NOT NULL,
    at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    ip          VARCHAR(64),
    CONSTRAINT ck_sign_in_event_kind CHECK (kind IN (
        'SIGNED_IN',           -- the right password (or the right password and then a new one)
        'FAILED',              -- a wrong username or password, or a closed login
        'REFUSED_LOCKED',      -- refused without checking the password: too many failures; never counted as one
        'TEMPORARY_PASSWORD',  -- an administrator issued a one-time password
        'PASSWORD_CHANGED',    -- the person chose a password
        'PASSWORD_RESET',      -- the person reset by texted code; ends a lock like a sign-in does
        'CLOSED', 'OPENED'))
);
-- The lockout asks: how many failures for this username since its last sign-in or reset, in the last 15 minutes.
CREATE INDEX idx_sign_in_event_username ON login.sign_in_event (lower(username), at DESC);

GRANT SELECT, INSERT ON login.sign_in_event TO app_role;
GRANT USAGE ON SEQUENCE login.sign_in_event_event_id_seq TO app_role;

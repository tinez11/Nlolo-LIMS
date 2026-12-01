-- Module: login -- our own sign-in (2026-12-01, .scratch/own-java-login): Spring Authorization Server inside the
-- backend replaces Authentik. The logins, the keys that sign their tokens, and the authorizations behind every live
-- refresh token live here.
--
-- No row-level security: a login is looked up BEFORE anyone is signed in, so there is no tenant to scope by yet.
-- Each login carries its tenant, and the token carries it on from there. Only the login module reads these tables.

CREATE SCHEMA IF NOT EXISTS login;

-- One login per person. Agents and customers sign in with their phone number as the username; one person who is both
-- an agent and a customer keeps ONE login holding both workspaces. Staff logins never share with another workspace.
CREATE TABLE login.account (
    account_id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),   -- the token's sub
    username              VARCHAR(100) NOT NULL,
    password_hash         VARCHAR(200),                                 -- null until a password is issued
    active                BOOLEAN NOT NULL DEFAULT true,
    must_change_password  BOOLEAN NOT NULL DEFAULT true,
    workspaces            TEXT[] NOT NULL DEFAULT '{}',                 -- staff, agent, customer, regulator
    tenant_id             UUID NOT NULL,
    party_id              UUID,                                         -- agents and customers
    home_branch           VARCHAR(60),                                  -- staff
    job_roles             TEXT[] NOT NULL DEFAULT '{}',                 -- staff, read once at first sign-in
    display_name          VARCHAR(200) NOT NULL,
    phone                 VARCHAR(30),
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_account_workspaces CHECK (workspaces <@ ARRAY['staff', 'agent', 'customer', 'regulator']::TEXT[])
);
-- Usernames are matched case-insensitively: "Staff.Finance" and "staff.finance" are one login.
CREATE UNIQUE INDEX ux_account_username ON login.account (lower(username));
CREATE INDEX idx_account_party ON login.account (party_id) WHERE party_id IS NOT NULL;

-- The keys that sign tokens. The private half is encrypted (AES-GCM) with a key from the settings, never stored in the
-- clear; the public half is published at the JWKS endpoint. Kept in the database so a restart signs nobody out.
-- A retired key stays published until every token it signed has expired.
CREATE TABLE login.signing_key (
    key_id           VARCHAR(64) PRIMARY KEY,
    public_key       BYTEA NOT NULL,          -- X.509 SubjectPublicKeyInfo
    private_key_enc  BYTEA NOT NULL,          -- PKCS#8, AES-GCM: 12-byte IV followed by the ciphertext
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    retired_at       TIMESTAMPTZ
);

-- Spring Authorization Server's own table, its documented shape with PostgreSQL's text for blob. Its JDBC service
-- names the table without a schema, so it lives in public, where the application's search path finds it.
CREATE TABLE public.oauth2_authorization (
    id                             VARCHAR(100) NOT NULL,
    registered_client_id           VARCHAR(100) NOT NULL,
    principal_name                 VARCHAR(200) NOT NULL,
    authorization_grant_type       VARCHAR(100) NOT NULL,
    authorized_scopes              VARCHAR(1000) DEFAULT NULL,
    attributes                     TEXT DEFAULT NULL,
    state                          VARCHAR(500) DEFAULT NULL,
    authorization_code_value       TEXT DEFAULT NULL,
    authorization_code_issued_at   TIMESTAMP DEFAULT NULL,
    authorization_code_expires_at  TIMESTAMP DEFAULT NULL,
    authorization_code_metadata    TEXT DEFAULT NULL,
    access_token_value             TEXT DEFAULT NULL,
    access_token_issued_at         TIMESTAMP DEFAULT NULL,
    access_token_expires_at        TIMESTAMP DEFAULT NULL,
    access_token_metadata          TEXT DEFAULT NULL,
    access_token_type              VARCHAR(100) DEFAULT NULL,
    access_token_scopes            VARCHAR(1000) DEFAULT NULL,
    oidc_id_token_value            TEXT DEFAULT NULL,
    oidc_id_token_issued_at        TIMESTAMP DEFAULT NULL,
    oidc_id_token_expires_at       TIMESTAMP DEFAULT NULL,
    oidc_id_token_metadata         TEXT DEFAULT NULL,
    refresh_token_value            TEXT DEFAULT NULL,
    refresh_token_issued_at        TIMESTAMP DEFAULT NULL,
    refresh_token_expires_at       TIMESTAMP DEFAULT NULL,
    refresh_token_metadata         TEXT DEFAULT NULL,
    user_code_value                TEXT DEFAULT NULL,
    user_code_issued_at            TIMESTAMP DEFAULT NULL,
    user_code_expires_at           TIMESTAMP DEFAULT NULL,
    user_code_metadata             TEXT DEFAULT NULL,
    device_code_value              TEXT DEFAULT NULL,
    device_code_issued_at          TIMESTAMP DEFAULT NULL,
    device_code_expires_at         TIMESTAMP DEFAULT NULL,
    device_code_metadata           TEXT DEFAULT NULL,
    PRIMARY KEY (id)
);
-- The service finds an authorization by the token presented; these are its lookups. Hash indexes: the values are long.
CREATE INDEX idx_oauth2_authorization_state ON public.oauth2_authorization USING hash (state);
CREATE INDEX idx_oauth2_authorization_code ON public.oauth2_authorization USING hash (authorization_code_value);
CREATE INDEX idx_oauth2_authorization_access ON public.oauth2_authorization USING hash (access_token_value);
CREATE INDEX idx_oauth2_authorization_refresh ON public.oauth2_authorization USING hash (refresh_token_value);
CREATE INDEX idx_oauth2_authorization_principal ON public.oauth2_authorization (principal_name);

GRANT USAGE ON SCHEMA login TO app_role;
GRANT SELECT, INSERT, UPDATE ON login.account TO app_role;
GRANT SELECT, INSERT, UPDATE ON login.signing_key TO app_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON public.oauth2_authorization TO app_role;

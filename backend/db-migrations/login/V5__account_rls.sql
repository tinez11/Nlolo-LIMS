-- Row-level security on login.account (2026-12-02, ticket 13 of .scratch/own-java-login; found by
-- TenantTableRlsCoverageIntegrationTest).
--
-- NOT the platform's usual fail-closed form, on purpose. A login is found by its username BEFORE anyone is signed in:
-- the sign-in pages and the token endpoint run with no tenant set (TenantAwareDataSource RESETs
-- app.current_tenant_id), and must see every login, or nobody could sign in. Inside a tenant's request -- the API,
-- where Users and roles, agent logins and portal invites manage logins -- only that tenant's logins are visible or
-- writable, so one tenant can never read or change another's.
--
-- Usernames stay unique across tenants: the unique index sees every row, so a name taken in another tenant is still
-- refused (as UsernameTaken), without that tenant's login becoming visible.
ALTER TABLE login.account ENABLE ROW LEVEL SECURITY;

CREATE POLICY account_tenant_isolation ON login.account
    USING (NULLIF(current_setting('app.current_tenant_id', true), '') IS NULL
           OR tenant_id = NULLIF(current_setting('app.current_tenant_id', true), '')::uuid);

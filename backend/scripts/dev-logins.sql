-- DEV ONLY: the dev test users' logins in our own sign-in (2026-12-01, ticket 11 of .scratch/own-java-login),
-- replacing Authentik's dev blueprint (deploy/authentik/blueprints/dev/dev-users.yaml): the same usernames, names,
-- workspaces, home branches and job roles, password devpassword. Applied by seed-lib.sh's ensure_dev_logins, as
-- the postgres superuser; never shipped (smoke.sh refuses dev users on a server).
--
-- Safe to run again: a username that already has a login is left alone (Authentik's `state: created`), so a party_id
-- the seed wrote, or a password changed by hand, survives.
--
-- A staff login takes the id of the staff record already holding its username, when there is one: the platform keys
-- staff by the token's sub, and a new id would make a SECOND staff record at the next sign-in with none of the first
-- one's roles (the duplicate-staff trap, 2026-11-08). With no staff record yet, a new id, and the job roles below are
-- imported at the first sign-in.

WITH dev(username, display_name, workspaces, home_branch, job_roles, phone) AS (VALUES
    ('staff.underwriter',      'Halima Underwriter', '{staff}'::text[],          'DSM', '{UNDERWRITER}'::text[], NULL),
    ('staff.senior',           'Josephat Senior',    '{staff}'::text[],          'DSM', '{UNDERWRITER,SENIOR_UNDERWRITER}'::text[], NULL),
    ('staff.assessor',         'Daudi Assessor',     '{staff}'::text[],          'DSM', '{CLAIMS_ASSESSOR}'::text[], NULL),
    ('staff.manager',          'Fatuma Manager',     '{staff}'::text[],          'DSM', '{CLAIMS_MANAGER}'::text[], NULL),
    ('staff.management',       'Baraka Director',    '{staff}'::text[],          'DSM', '{MANAGEMENT}'::text[], NULL),
    ('staff.finance',          'Rehema Finance',     '{staff}'::text[],          'ARU', '{FINANCE_OFFICER}'::text[], NULL),
    ('staff.finance-approver', 'Baraka Approver',    '{staff}'::text[],          'DSM', '{FINANCE_OFFICER,FINANCE_APPROVER}'::text[], NULL),
    ('staff.service',          'Neema Service',      '{staff}'::text[],          'DSM', '{CUSTOMER_SERVICE_REP}'::text[], NULL),
    ('staff.admin',            'Asha Admin',         '{staff}'::text[],          'DSM',
        '{ADMIN,FINANCE_OFFICER,UNDERWRITER,CLAIMS_ASSESSOR,CLAIMS_MANAGER,CUSTOMER_SERVICE_REP}'::text[], NULL),
    ('e2e.sign-in-code',       'Sign-in Code Tester', '{staff}'::text[],         'DSM', '{UNDERWRITER}'::text[], '+255700000099'),
    ('agent.senior',           'Juma Senior',        '{agent}'::text[],          NULL,  '{}'::text[], NULL),
    ('agent.junior',           'Neema Junior',       '{agent}'::text[],          NULL,  '{}'::text[], NULL),
    ('customer.owner',         'Amina Owner',        '{customer}'::text[],       NULL,  '{}'::text[], NULL),
    ('customer.other',         'Baraka Other',       '{customer}'::text[],       NULL,  '{}'::text[], NULL),
    ('agent.customer',         'Rehema Both',        '{agent,customer}'::text[], NULL,  '{}'::text[], NULL),
    ('regulator.tira',         'Salum Tira',         '{regulator}'::text[],      NULL,  '{TIRA_READ_ONLY}'::text[], NULL)
)
INSERT INTO login.account (account_id, username, password_hash, active, must_change_password, workspaces, tenant_id,
                           home_branch, job_roles, display_name, phone)
SELECT COALESCE(
           (SELECT s.user_id FROM iam.staff_user s
             WHERE s.tenant_id = '11111111-1111-1111-1111-111111111111' AND lower(s.username) = lower(d.username)
               AND 'staff' = ANY (d.workspaces)
             ORDER BY s.created_at LIMIT 1),
           gen_random_uuid()),
       d.username,
       -- bcrypt of "devpassword"
       '{bcrypt}$2a$10$aNnQu7twxT0./ucTJz1bgOqCMSKMl8sHhtRyQR34Ra/3hVTljd6Zq',
       true, false, d.workspaces, '11111111-1111-1111-1111-111111111111', d.home_branch, d.job_roles, d.display_name,
       d.phone
FROM dev d
ON CONFLICT ((lower(username))) DO NOTHING;

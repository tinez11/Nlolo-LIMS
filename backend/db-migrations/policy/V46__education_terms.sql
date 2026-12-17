-- db-migrations/policy/V46__education_terms.sql
-- An education-formula policy's terms (education formula cover, Step 2, 2026-12-17): the customer's options as they
-- were accepted (underwriting V25), the commission basis the case was priced on, and the formula's figures at issue.
-- Written once, by issuance, in the same transaction as the policy. The policy row keeps the premium actually charged
-- (after any underwriting loading); formula_premium is the formula's alone, before it.
--
-- maturity_fund is what the maturity pays (Step 2 Task 4): the target grown by inflation protection. instalment_amount
-- and instalment_count are what the payout option pays from maturity (Step 4); null and 0 on a lump sum.

CREATE TABLE policy.education_terms (
    policy_number         VARCHAR(20) PRIMARY KEY REFERENCES policy.policy (policy_number),
    tenant_id             UUID NOT NULL,
    mode                  VARCHAR(10) NOT NULL CHECK (mode IN ('TARGET', 'BUDGET')),
    amount                NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    ptd                   BOOLEAN NOT NULL,
    ci                    BOOLEAN NOT NULL,
    inflation_percent     NUMERIC(7, 4) NOT NULL CHECK (inflation_percent >= 0 AND inflation_percent <= 20),
    payout                VARCHAR(12) NOT NULL CHECK (payout IN ('LUMP_SUM', 'INSTALMENTS')),
    instalment_years      INTEGER CHECK (instalment_years >= 1),
    instalment_frequency  VARCHAR(12) CHECK (instalment_frequency IN ('ANNUAL', 'SEMI_ANNUAL', 'QUARTERLY', 'MONTHLY')),
    channel               VARCHAR(10) NOT NULL CHECK (channel IN ('AGENT', 'DIRECT')),
    original_sum_assured  NUMERIC(19, 2) NOT NULL CHECK (original_sum_assured > 0),
    maturity_fund         NUMERIC(19, 2) NOT NULL CHECK (maturity_fund > 0),
    immediate_benefit     NUMERIC(19, 2) NOT NULL CHECK (immediate_benefit >= 0),
    instalment_amount     NUMERIC(19, 2) CHECK (instalment_amount > 0),
    instalment_count      INTEGER NOT NULL CHECK (instalment_count >= 0),
    formula_premium       NUMERIC(19, 2) NOT NULL CHECK (formula_premium > 0),
    recorded_by           VARCHAR(255) NOT NULL,
    recorded_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT education_terms_instalments CHECK (
        (payout = 'INSTALMENTS') = (instalment_years IS NOT NULL AND instalment_frequency IS NOT NULL
            AND instalment_amount IS NOT NULL AND instalment_count > 0)),
    CONSTRAINT education_terms_lump_sum CHECK (
        payout = 'INSTALMENTS' OR (instalment_years IS NULL AND instalment_frequency IS NULL
            AND instalment_amount IS NULL AND instalment_count = 0))
);

ALTER TABLE policy.education_terms ENABLE ROW LEVEL SECURITY;
CREATE POLICY education_terms_tenant_isolation ON policy.education_terms
    USING (tenant_id = NULLIF(current_setting('app.current_tenant_id', true), '')::uuid);

GRANT SELECT, INSERT ON policy.education_terms TO app_role;

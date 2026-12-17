-- db-migrations/underwriting/V25__education_choice.sql
-- An education-formula case's options (education formula cover, Step 2, 2026-12-17): what the customer wants (a target,
-- or what they can pay), the riders, inflation protection and how the education money is paid. The term, the premium
-- frequency and the commission basis are the case's own and are not repeated here. Changeable until the case is
-- decided; priced only by ProductApi.quoteEducation.
--
-- The instalment bounds (years x payments a year, at most 120) are the pricer's, so they are not repeated here either:
-- a row is only ever written after the pricer accepted it.

CREATE TABLE underwriting.education_choice (
    case_id               UUID PRIMARY KEY REFERENCES underwriting.underwriting_case (case_id),
    tenant_id             UUID NOT NULL,
    mode                  VARCHAR(10) NOT NULL CHECK (mode IN ('TARGET', 'BUDGET')),
    amount                NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    ptd                   BOOLEAN NOT NULL,
    ci                    BOOLEAN NOT NULL,
    inflation_percent     NUMERIC(7, 4) NOT NULL DEFAULT 0 CHECK (inflation_percent >= 0 AND inflation_percent <= 20),
    payout                VARCHAR(12) NOT NULL CHECK (payout IN ('LUMP_SUM', 'INSTALMENTS')),
    instalment_years      INTEGER CHECK (instalment_years >= 1),
    instalment_frequency  VARCHAR(12) CHECK (instalment_frequency IN ('ANNUAL', 'SEMI_ANNUAL', 'QUARTERLY', 'MONTHLY')),
    recorded_by           VARCHAR(255) NOT NULL,
    recorded_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT education_choice_instalments CHECK (
        (payout = 'INSTALMENTS') = (instalment_years IS NOT NULL AND instalment_frequency IS NOT NULL)),
    CONSTRAINT education_choice_lump_sum CHECK (
        payout = 'INSTALMENTS' OR (instalment_years IS NULL AND instalment_frequency IS NULL))
);

ALTER TABLE underwriting.education_choice ENABLE ROW LEVEL SECURITY;
CREATE POLICY education_choice_tenant_isolation ON underwriting.education_choice
    USING (tenant_id = NULLIF(current_setting('app.current_tenant_id', true), '')::uuid);

GRANT SELECT, INSERT, UPDATE ON underwriting.education_choice TO app_role;

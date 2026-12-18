-- db-migrations/distribution/V14__education_commission.sql
-- An education-formula plan pays its agent what the premium priced (2026-12-18): a fixed commission on each payment,
-- one amount for payments due in the first 12 months from commencement and one after, taken from policy.PolicyActivated.
-- When set, no commission plan is read for the policy and no override is paid (the formula prices none). Null on every
-- other policy. commencement_date dates those 12 months; null on rows written before V14.
-- Re-runnable: migrate.sh is not idempotent.
ALTER TABLE distribution.policy_projection ADD COLUMN IF NOT EXISTS commencement_date DATE;
ALTER TABLE distribution.policy_projection ADD COLUMN IF NOT EXISTS formula_commission_first_year NUMERIC(19, 2);
ALTER TABLE distribution.policy_projection ADD COLUMN IF NOT EXISTS formula_commission_renewal NUMERIC(19, 2);
ALTER TABLE distribution.policy_projection DROP CONSTRAINT IF EXISTS policy_projection_formula_commission;
ALTER TABLE distribution.policy_projection ADD CONSTRAINT policy_projection_formula_commission CHECK (
    (formula_commission_first_year IS NULL) = (formula_commission_renewal IS NULL)
    AND (formula_commission_first_year IS NULL OR (formula_commission_first_year >= 0 AND formula_commission_renewal >= 0)));

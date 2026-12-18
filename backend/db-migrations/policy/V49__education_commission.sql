-- db-migrations/policy/V49__education_commission.sql
-- The agent's commission on an education-formula plan (2026-12-18): the amounts on each payment that the formula
-- priced the premium with -- one for every payment in the first 12 months, one for every payment after. Worked out at
-- issue, nil on a direct sale; null on a plan issued before this column, which earns from a commission plan as before.
-- Re-runnable, as test classes may apply it from more than one list.
ALTER TABLE policy.education_terms ADD COLUMN IF NOT EXISTS commission_first_year NUMERIC(19, 2);
ALTER TABLE policy.education_terms ADD COLUMN IF NOT EXISTS commission_renewal NUMERIC(19, 2);
ALTER TABLE policy.education_terms DROP CONSTRAINT IF EXISTS education_terms_commission;
ALTER TABLE policy.education_terms ADD CONSTRAINT education_terms_commission CHECK (
    (commission_first_year IS NULL) = (commission_renewal IS NULL)
    AND (commission_first_year IS NULL OR (commission_first_year >= 0 AND commission_renewal >= 0)));

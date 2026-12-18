-- db-migrations/policy/V48__education_payout_phase.sql
-- An education plan paid in instalments after it matures (education formula cover, Step 4, 2026-12-17):
--   payouts_remaining -- instalments not yet paid, kept by the payout module as each is paid; null until maturity;
--   payouts_ended_on  -- the day the last instalment was paid: the plan is finished then, not at maturity, so the
--                        IFRS 17 extract and the regulator's returns keep it as money still owed until this date;
--   parent_died_on    -- recorded by staff when the parent dies during the instalment years (no claim is possible on a
--                        matured plan): every unpaid instalment then goes to the beneficiary.
-- Re-runnable, as test classes may apply it from more than one list.
ALTER TABLE policy.education_terms ADD COLUMN IF NOT EXISTS payouts_remaining INTEGER;
ALTER TABLE policy.education_terms ADD COLUMN IF NOT EXISTS payouts_ended_on DATE;
ALTER TABLE policy.education_terms ADD COLUMN IF NOT EXISTS parent_died_on DATE;
ALTER TABLE policy.education_terms DROP CONSTRAINT IF EXISTS education_terms_payouts_remaining;
ALTER TABLE policy.education_terms
    ADD CONSTRAINT education_terms_payouts_remaining CHECK (payouts_remaining IS NULL OR payouts_remaining >= 0);

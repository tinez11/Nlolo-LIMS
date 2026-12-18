-- db-migrations/policy/V47__education_event.sql
-- The one insured event an education plan pays (education formula cover, Step 3, 2026-12-17): the first settled
-- death, disability or critical-illness claim. Recorded so a second event claim is refused by name, and so the policy
-- page can say the claim was paid while the plan runs on to its maturity. Both null until then, or both set.
-- Re-runnable (IF NOT EXISTS / DROP ... IF EXISTS), as test classes may apply it from more than one list.
ALTER TABLE policy.education_terms ADD COLUMN IF NOT EXISTS event_date DATE;
ALTER TABLE policy.education_terms ADD COLUMN IF NOT EXISTS event_claim_id UUID;
ALTER TABLE policy.education_terms DROP CONSTRAINT IF EXISTS education_terms_event;
ALTER TABLE policy.education_terms
    ADD CONSTRAINT education_terms_event CHECK ((event_date IS NULL) = (event_claim_id IS NULL));

GRANT UPDATE ON policy.education_terms TO app_role;

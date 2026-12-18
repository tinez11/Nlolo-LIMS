-- db-migrations/benefitpayout/V7__pays_beneficiary.sql
-- An education plan's maturity after the parent's death (education formula cover, Step 3, 2026-12-17): still owed,
-- and paid to the beneficiary named on the policy. The reviewer types the payee as for any payout; this flag tells them
-- whose number it is. Re-runnable, as V6 is: test classes apply it from the shared list and from their own.
ALTER TABLE IF EXISTS benefitpayout.payout_instalment
    ADD COLUMN IF NOT EXISTS pays_beneficiary BOOLEAN NOT NULL DEFAULT false;

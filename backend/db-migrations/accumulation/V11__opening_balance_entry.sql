-- db-migrations/accumulation/V11__opening_balance_entry.sql
-- Savings brought across at migration (2026-12-21, savings review answer 2): the balance a customer already had in
-- the old administration system, credited once, with no fees. Its own entry type, not TRANSFER_IN: a transfer in is
-- new money from another scheme and is charged and booked as cash received; this is money the company already held,
-- booked against 9190 Opening balance / data migration suspense.
ALTER TABLE accumulation.ledger_entry DROP CONSTRAINT ledger_entry_entry_type_check;
ALTER TABLE accumulation.ledger_entry ADD CONSTRAINT ledger_entry_entry_type_check CHECK (entry_type IN (
    'CONTRIBUTION','TOP_UP','TRANSFER_IN','ALLOCATION_CHARGE','POLICY_FEE','INTEREST','WITHDRAWAL',
    'SURRENDER','MATURITY','DEATH_CLAIM','FREE_LOOK_REFUND','ADJUSTMENT','REVERSAL','VESTING','OPENING_BALANCE'));

package tz.co.nlolo.lifeplatform.accumulation.api;

/** Every kind of financial transaction an account can carry. The database CHECK mirrors this list. */
public enum EntryType {
    CONTRIBUTION, TOP_UP, TRANSFER_IN, ALLOCATION_CHARGE, POLICY_FEE, INTEREST, WITHDRAWAL,
    SURRENDER, MATURITY, DEATH_CLAIM, FREE_LOOK_REFUND, ADJUSTMENT, REVERSAL,
    /** A pension vested (product step 5 D2): the balance buys the annuity on the same policy (V4). */
    VESTING,
    /** Savings brought across from the old system at migration, once, with no fees (V11, 2026-12-21). */
    OPENING_BALANCE
}

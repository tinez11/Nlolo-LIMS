package tz.co.nlolo.lifeplatform.annuity;

import tz.co.nlolo.lifeplatform.accumulation.DepositTestMigrations;

import java.util.stream.Stream;

/**
 * Every migration an annuity's path reaches (product step 5): the deposit list -- issuance,
 * billing's single premium, the payment rail -- plus the annuity's own. One list for every annuity
 * test class, so the next migration is added once. Each later D1 task appends its own here.
 */
public final class AnnuityTestMigrations {
    private AnnuityTestMigrations() {}

    private static final String[] ANNUITY = {
        "db-migrations/product/V22__annuity_terms.sql",
        "db-migrations/product/V23__vesting_terms.sql",
        "db-migrations/underwriting/V14__annuity_choice.sql",
        "db-migrations/underwriting/V15__deferred_annuity_choice.sql",
        // benefitpayout V2 and V3 arrive through DepositTestMigrations, which every benefitpayout class sweeps.
        "db-migrations/payment/V11__annuity_purpose.sql",
        "db-migrations/policy/V33__annuity_ended_status.sql",
        "db-migrations/claims/V1__create_claims_schema.sql",
        "db-migrations/claims/V2__grants_rls_money_checks_evidence_and_settlement_columns.sql",
        "db-migrations/claims/V3__registration_idempotency_key.sql",
        "db-migrations/claims/V5__claim_policy_member.sql",
        "db-migrations/claims/V6__exclusion_decline.sql",
        "db-migrations/claims/V7__claim_assessment_assessor_name.sql",
        "db-migrations/claims/V8__claim_evidence_uploaded_by_name.sql",
        "db-migrations/claims/V9__zero_annuity_settlement.sql",
        "db-migrations/claims/V11__claim_document_request.sql",
        "db-migrations/claims/V12__claim_settled_at.sql",
        "db-migrations/claims/V13__credit_life_statement_evidence.sql",
        "db-migrations/annuity/V1__create_annuity_schema.sql",
        // D2: after the deposit list's accumulation, benefitpayout and payment migrations.
        "db-migrations/accumulation/V4__vesting_entry.sql", "db-migrations/accumulation/V10__acted_alone.sql",
        "db-migrations/benefitpayout/V5__commutation_kind.sql", "db-migrations/benefitpayout/V6__acted_alone.sql", "db-migrations/benefitpayout/V7__pays_beneficiary.sql",
        "db-migrations/payment/V12__commutation_purpose.sql", "db-migrations/payment/V21__acted_alone.sql",
        "db-migrations/policy/V34__annuity_vesting.sql", "db-migrations/policy/V45__acted_alone.sql",
        "db-migrations/annuity/V2__deferred_annuities.sql",
    };

    public static final String[] ALL = Stream.concat(Stream.of(DepositTestMigrations.ALL), Stream.of(ANNUITY))
        .toArray(String[]::new);
}

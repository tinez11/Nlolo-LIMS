package tz.co.nlolo.lifeplatform.accumulation;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.TenantContext;
import tz.co.nlolo.lifeplatform.accumulation.api.*;
import tz.co.nlolo.lifeplatform.policy.api.PolicyApi;
import tz.co.nlolo.lifeplatform.policy.api.PolicyStatus;
import tz.co.nlolo.lifeplatform.accumulation.application.AccumulationApiImpl;
import java.util.Map;
import tz.co.nlolo.lifeplatform.product.api.AccumulationChargeRow;
import tz.co.nlolo.lifeplatform.product.api.AccumulationPlan;
import tz.co.nlolo.lifeplatform.product.api.ValueBasis;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The month-end run against a real database: interest then the fee for each completed month, once per
 * policy and month however often it runs, nothing for an account never paid into, and an account that
 * cannot pay its fee closing at zero and lapsing its policy.
 */
@Testcontainers
@SpringBootTest(classes = Application.class)
@Import(AccumulationTestFixtures.class)
class MonthEndIntegrationTest {

    @Container
    static PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @BeforeAll
    static void applyMigrations() throws Exception {
        MigrationTestSupport.applyMigration(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(),
            "db-migrations/party/V1__create_party_schema.sql",
            "db-migrations/party/V2__individual_person_record.sql",
            "db-migrations/party/V4__registered_by_agent.sql",
            "db-migrations/party/V5__registered_by_name.sql",
            "db-migrations/party/V6__client_reference.sql",
            "db-migrations/party/V7__kyc_decided_by_name.sql", "db-migrations/party/V8__preferred_language.sql",
            "db-migrations/product/V1__create_product_schema.sql",
            "db-migrations/product/V2__base_rate_table.sql",
            "db-migrations/product/V3__base_rate_structured_age.sql",
            "db-migrations/product/V4__rating_table_unique_band.sql",
            "db-migrations/product/V5__rating_table_age_bounds.sql",
            "db-migrations/product/V6__eligibility_bounds.sql",
            "db-migrations/product/V9__rating_table_sum_assured_bounds.sql",
            "db-migrations/product/V10__ifrs_measurement_model_on_version.sql",
            "db-migrations/product/V11__frequency_loading.sql",
            "db-migrations/product/V12__tira_filing.sql",
            "db-migrations/product/V13__benefit_calculation_method.sql",
            "db-migrations/product/V15__exclusion_periods.sql",
            "db-migrations/product/V16__base_rate_term_bands.sql",
            "db-migrations/product/V17__cash_value.sql",
            "db-migrations/product/V18__payout_schedule.sql",
            "db-migrations/product/V19__accumulation_terms.sql",
            "db-migrations/product/V20__deposit_rate_grid.sql",
            "db-migrations/product/V21__bonus_terms.sql",
            "db-migrations/product/V27__ifrs17_classification.sql",
            "db-migrations/product/V28__survival_investment_component.sql",
            "db-migrations/product/V29__funeral_group_rate.sql",
            "db-migrations/product/V30__funeral_group_rate_period.sql",
            "db-migrations/product/V31__online_listing.sql",
            "db-migrations/product/V32__account_charges.sql",
            "db-migrations/product/V33__term_account_rate_band.sql",
            "db-migrations/product/V34__version_account_charges.sql",
            "db-migrations/product/V35__product_description.sql",
            "db-migrations/accumulation/V1__create_accumulation_schema.sql",
            "db-migrations/accumulation/V6__withdrawal_payout_route.sql",
            "db-migrations/accumulation/V9__withdrawal_rejection.sql", "db-migrations/accumulation/V10__acted_alone.sql",
            "db-migrations/accumulation/V7__top_up_methods.sql",
            "db-migrations/benefitpayout/V1__create_benefitpayout_schema.sql",
            "db-migrations/benefitpayout/V2__annuity_streams.sql",
            "db-migrations/benefitpayout/V3__withholding.sql",
            "db-migrations/benefitpayout/V4__withholding_rule_end.sql", "db-migrations/benefitpayout/V6__acted_alone.sql", "db-migrations/benefitpayout/V7__pays_beneficiary.sql",
            "db-migrations/underwriting/V1__create_underwriting_schema.sql",
            "db-migrations/underwriting/V2__agent_of_record.sql",
            "db-migrations/underwriting/V3__medical_disclosure_recorded_by.sql",
            "db-migrations/underwriting/V4__proposal_identity.sql",
            "db-migrations/underwriting/V5__explicit_decision.sql",
            "db-migrations/underwriting/V6__proposal_terms_and_beneficiaries.sql",
            "db-migrations/underwriting/V8__rating_multiplier.sql",
            "db-migrations/underwriting/V9__group_proposal.sql",
            "db-migrations/underwriting/V10__issuance_failure.sql",
            "db-migrations/underwriting/V11__member_evidence_case.sql",
            "db-migrations/underwriting/V18__sale_channel_and_branch.sql",
            "db-migrations/underwriting/V19__group_funeral_proposal.sql",
            "db-migrations/underwriting/V20__sale_lock_backfill.sql",
            "db-migrations/underwriting/V21__case_account_charges.sql",
            "db-migrations/underwriting/V24__term_account_rate.sql",
            "db-migrations/refdata/V1__create_refdata_schema.sql",
            "db-migrations/refdata/V2__seed_policy_loan_parameters.sql",
            "db-migrations/refdata/V8__ifrs17_branches_and_channels.sql",
            "db-migrations/refdata/V9__journal_reason_codes.sql",
            "db-migrations/policy/V1__create_policy_schema.sql",
            "db-migrations/policy/V2__endorsement_append_only_and_money_checks.sql",
            "db-migrations/policy/V3__premium_fields.sql",
            "db-migrations/policy/V4__underwriting_case_id.sql",
            "db-migrations/policy/V5__beneficiary_party_index.sql",
            "db-migrations/policy/V6__policy_term.sql",
            "db-migrations/policy/V7__life_assured.sql",
            "db-migrations/policy/V10__one_policy_per_underwriting_case.sql",
            "db-migrations/policy/V11__not_taken_up_status.sql",
            "db-migrations/policy/V24__issuance_record.sql",
            "db-migrations/policy/V27__expired_status.sql",
            "db-migrations/policy/V28__policies_due_to_expire.sql",
            "db-migrations/policy/V29__paid_up.sql",
            "db-migrations/policy/V30__surrender.sql",
            "db-migrations/policy/V31__free_look_status.sql",
            "db-migrations/policy/V37__sale_classification.sql",
            "db-migrations/policy/V38__group_funeral_scheme.sql",
            "db-migrations/policy/V40__commencement_never_null.sql",
            "db-migrations/policy/V41__policy_account_charges.sql",
            "db-migrations/policy/V42__surrender_payout_route.sql", "db-migrations/policy/V45__acted_alone.sql",
            "db-migrations/audit/V1__create_audit_schema.sql",
            "db-migrations/audit/V2__rls_fail_closed.sql",
            "db-migrations/audit/V3__q4_2026_partitions.sql");
    }

    private static final UUID TENANT = UUID.randomUUID();

    @Autowired private AccumulationTestFixtures fixtures;
    @Autowired private AccumulationApiImpl api;
    @Autowired private PolicyApi policyApi;

    private <T> T asTenant(java.util.function.Supplier<T> work) {
        TenantContext.set(TENANT);
        try { return work.get(); } finally { TenantContext.clear(); }
    }
    private void runMonthEnds(String policyNumber, LocalDate today) {
        asTenant(() -> { api.postMonthEnds(policyNumber, today); return null; });
    }
    private List<LedgerEntryView> entriesOf(String p) { return asTenant(() -> api.entries(p)); }

    /** Commenced on the 1st of the month three months ago, 100,000 paid on day one. */
    private String funded() {
        LocalDate start = LocalDate.now().withDayOfMonth(1).minusMonths(3);
        var issued = fixtures.issueSavingsPlan(TENANT, AccumulationTestFixtures.SAVINGS, start);
        fixtures.collectPremium(TENANT, issued.policyNumber(), UUID.randomUUID(), new BigDecimal("100000.00"), start);
        return issued.policyNumber();
    }

    @Test
    void eachCompletedMonthPostsInterestThenTheFee() {
        String policy = funded();
        runMonthEnds(policy, LocalDate.now());
        List<LedgerEntryView> monthEnds = entriesOf(policy).stream()
            .filter(e -> e.sourceType().equals("month-end")).toList();
        // Three completed months, two entries each.
        assertThat(monthEnds).extracting(LedgerEntryView::type).containsExactly(
            EntryType.INTEREST, EntryType.POLICY_FEE, EntryType.INTEREST, EntryType.POLICY_FEE,
            EntryType.INTEREST, EntryType.POLICY_FEE);
        assertThat(monthEnds).filteredOn(e -> e.type() == EntryType.POLICY_FEE)
            .allSatisfy(e -> assertThat(e.amount()).isEqualByComparingTo("-1000.00"));
        assertThat(monthEnds).filteredOn(e -> e.type() == EntryType.INTEREST)
            .allSatisfy(e -> assertThat(e.amount()).isPositive());
        // Each dated to its own month end.
        assertThat(monthEnds).allSatisfy(e ->
            assertThat(e.effectiveDate()).isEqualTo(e.effectiveDate().withDayOfMonth(e.effectiveDate().lengthOfMonth())));
    }

    @Test
    void runningTheMonthEndTwicePostsOnce() {
        String policy = funded();
        runMonthEnds(policy, LocalDate.now());
        int after = entriesOf(policy).size();
        runMonthEnds(policy, LocalDate.now());
        assertThat(entriesOf(policy)).hasSize(after);
    }

    @Test
    void twoPoliciesInTheSameMonthBothPost() {
        // The source ref names the policy; without it the second account's month would be
        // refused as a duplicate of the first's.
        String a = funded();
        String b = funded();
        runMonthEnds(a, LocalDate.now());
        runMonthEnds(b, LocalDate.now());
        assertThat(entriesOf(b)).anyMatch(e -> e.type() == EntryType.INTEREST);
    }

    @Test
    void aPartFirstMonthChargesNoFee() {
        LocalDate midMonth = LocalDate.now().withDayOfMonth(1).minusMonths(1).withDayOfMonth(15);
        var issued = fixtures.issueSavingsPlan(TENANT, AccumulationTestFixtures.SAVINGS, midMonth);
        fixtures.collectPremium(TENANT, issued.policyNumber(), UUID.randomUUID(), new BigDecimal("100000.00"), midMonth);
        runMonthEnds(issued.policyNumber(), LocalDate.now());
        assertThat(entriesOf(issued.policyNumber())).noneMatch(e -> e.type() == EntryType.POLICY_FEE);
    }

    @Test
    void anAccountNeverPaidIntoPostsNothingAndIsNotLapsed() {
        var issued = fixtures.issueSavingsPlan(TENANT, AccumulationTestFixtures.SAVINGS,
            LocalDate.now().withDayOfMonth(1).minusMonths(2));
        runMonthEnds(issued.policyNumber(), LocalDate.now());
        assertThat(entriesOf(issued.policyNumber())).isEmpty();
        assertThat(asTenant(() -> policyApi.getPolicy(issued.policyNumber())).status()).isNotEqualTo(PolicyStatus.LAPSED);
    }

    @Test
    void aFeeLargerThanTheBalanceTakesWhatIsThereClosesAndLapses() {
        LocalDate start = LocalDate.now().withDayOfMonth(1).minusMonths(3);
        var issued = fixtures.issueSavingsPlan(TENANT, AccumulationTestFixtures.SAVINGS, start);
        // 1,500 in, 5% allocation: 1,425. One fee of 1,000 leaves ~425 plus interest; the next takes the rest.
        fixtures.collectPremium(TENANT, issued.policyNumber(), UUID.randomUUID(), new BigDecimal("1500.00"), start);
        runMonthEnds(issued.policyNumber(), LocalDate.now());

        List<LedgerEntryView> entries = entriesOf(issued.policyNumber());
        LedgerEntryView last = entries.get(entries.size() - 1);
        assertThat(last.type()).isEqualTo(EntryType.POLICY_FEE);
        assertThat(last.balanceAfter()).isEqualByComparingTo("0.00");
        // A fee smaller than 1,000 -- it took only what was there.
        assertThat(last.amount().negate()).isLessThan(new BigDecimal("1000.00"));
        // And nothing after it: the closed account is not charged for the third month.
        assertThat(entries.stream().filter(e -> e.type() == EntryType.POLICY_FEE)).hasSize(2);
        assertThat(asTenant(() -> api.findAccount(issued.policyNumber())).orElseThrow().closedReason()).isEqualTo("EXHAUSTED");
        assertThat(asTenant(() -> policyApi.getPolicy(issued.policyNumber())).status()).isEqualTo(PolicyStatus.LAPSED);
    }

    @Test
    void aDeclaredRateAboveTheGuaranteeEarnsMoreThanTheGuarantee() {
        String guaranteed = funded();
        String declared = funded();
        // Approve 8% on the second product, effective long before its first month-end.
        UUID productId = asTenant(() -> api.findAccount(declared)).orElseThrow().productId();
        LocalDate from = LocalDate.now().withDayOfMonth(1).minusMonths(3);
        var proposal = asTenant(() -> api.proposeRate(productId, new BigDecimal("8"), from, "admin-one"));
        asTenant(() -> api.approveRate(proposal.declarationId(), "finance-two"));
        runMonthEnds(guaranteed, LocalDate.now());
        runMonthEnds(declared, LocalDate.now());
        assertThat(interestOf(declared)).isGreaterThan(interestOf(guaranteed));
    }

    private BigDecimal interestOf(String p) {
        return entriesOf(p).stream().filter(e -> e.type() == EntryType.INTEREST)
            .map(LedgerEntryView::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void reinstatementReopensAnExhaustedAccount() {
        LocalDate start = LocalDate.now().withDayOfMonth(1).minusMonths(3);
        var issued = fixtures.issueSavingsPlan(TENANT, AccumulationTestFixtures.SAVINGS, start);
        fixtures.collectPremium(TENANT, issued.policyNumber(), UUID.randomUUID(), new BigDecimal("1500.00"), start);
        runMonthEnds(issued.policyNumber(), LocalDate.now());
        fixtures.publish(TENANT, "policy.PolicyReinstated", Map.of("policyNumber", issued.policyNumber(),
            "reinstatedAt", java.time.Instant.now().toString()));
        assertThat(asTenant(() -> api.findAccount(issued.policyNumber())).orElseThrow().status()).isEqualTo(AccountStatus.OPEN);
    }

    // ---- Account charges chosen per policy (2026-10-09, product V32) --------------------------------------------

    @Autowired private tz.co.nlolo.lifeplatform.product.api.AccountChargeApi chargeApi;
    @Autowired private tz.co.nlolo.lifeplatform.policy.api.PolicyAccountChargeApi policyCharges;

    private UUID charge(String name, String when, String type, String amount) {
        return asTenant(() -> chargeApi.create(name + " " + UUID.randomUUID().toString().substring(0, 6), null, when, type,
            new BigDecimal(amount), "TZS", "finance-one").chargeId());
    }

    /** Commenced on the 1st three months ago, on the charges named, then 100,000 paid on day one. */
    private String fundedOn(UUID... chargeIds) {
        LocalDate start = LocalDate.now().withDayOfMonth(1).minusMonths(3);
        var issued = fixtures.issueSavingsPlan(TENANT, AccumulationTestFixtures.SAVINGS, start);
        asTenant(() -> { policyCharges.assignAccountCharges(issued.policyNumber(), List.of(chargeIds)); return null; });
        fixtures.collectPremium(TENANT, issued.policyNumber(), UUID.randomUUID(), new BigDecimal("100000.00"), start);
        return issued.policyNumber();
    }

    @Test
    void chosenChargesReplaceTheProductsOwnAndBookAsCharges() {
        String policy = fundedOn(charge("Deposit fee", "DEPOSIT", "PERCENT", "2"),
            charge("Opening fee", "OPENING", "FLAT", "500"), charge("Monthly fee", "MONTHLY", "FLAT", "300"));
        runMonthEnds(policy, LocalDate.now());

        List<LedgerEntryView> entries = entriesOf(policy);
        // The deposit: 2% of it and the one-off opening fee -- not the product's own 5%.
        assertThat(entries).filteredOn(e -> e.type() == EntryType.ALLOCATION_CHARGE)
            .extracting(e -> e.amount().negate().setScale(2))
            .containsExactlyInAnyOrder(new BigDecimal("2000.00"), new BigDecimal("500.00"));
        assertThat(entries).filteredOn(e -> e.type() == EntryType.ALLOCATION_CHARGE)
            .anySatisfy(e -> assertThat(e.reason()).startsWith("Deposit fee").endsWith("(2%)"));
        // Each month-end: the chosen 300, not the product's 1,000.
        assertThat(entries).filteredOn(e -> e.type() == EntryType.POLICY_FEE).hasSize(3)
            .allSatisfy(e -> assertThat(e.amount()).isEqualByComparingTo("-300.00"));
    }

    // ---- Account charges a version picks (2026-10-22, product V34) ---------------------------------------------

    private UUID charge(String name, String when, String type, String amount, int fromYear, Integer toYear) {
        return asTenant(() -> chargeApi.create(name + " " + UUID.randomUUID().toString().substring(0, 6), null, when, type,
            new BigDecimal(amount), "TZS", fromYear, toYear, "finance-one").chargeId());
    }

    /** SAVINGS' terms with no rows of their own, charged by the Account charges named. */
    private static AccumulationPlan onCharges(UUID... chargeIds) {
        var s = AccumulationTestFixtures.SAVINGS;
        return new AccumulationPlan(ValueBasis.ACCOUNT, s.guaranteedRatePercent(), s.minimumBalance(), List.of(), null,
            null, List.of(chargeIds));
    }

    @Test
    void aVersionsChargesChargeItsPoliciesByPolicyYear() {
        LocalDate start = LocalDate.now().withDayOfMonth(1).minusMonths(14);
        var issued = fixtures.issueSavingsPlan(TENANT, onCharges(
            charge("Premium allocation", "PREMIUM", "PERCENT", "2", 1, null),
            charge("Transfer-in allocation", "TRANSFER_IN", "PERCENT", "3", 1, null),
            charge("Monthly fee", "MONTHLY", "FLAT", "300", 1, 1),
            charge("Monthly fee", "MONTHLY", "FLAT", "700", 2, null)), start);
        fixtures.collectPremium(TENANT, issued.policyNumber(), UUID.randomUUID(), new BigDecimal("100000.00"), start);
        runMonthEnds(issued.policyNumber(), LocalDate.now());

        List<LedgerEntryView> entries = entriesOf(issued.policyNumber());
        // A premium takes the premium charge, not the transfer-in one -- as the version's own rows did.
        assertThat(entries).filteredOn(e -> e.type() == EntryType.ALLOCATION_CHARGE)
            .singleElement().satisfies(e -> assertThat(e.amount()).isEqualByComparingTo("-2000.00"));
        // Year 1's fee for its twelve months, year 2's after.
        assertThat(entries).filteredOn(e -> e.type() == EntryType.POLICY_FEE)
            .extracting(e -> e.amount().negate().setScale(2))
            .containsExactly(java.util.stream.Stream.concat(
                java.util.Collections.nCopies(12, new BigDecimal("300.00")).stream(),
                java.util.Collections.nCopies(2, new BigDecimal("700.00")).stream()).toArray(BigDecimal[]::new));
    }

    @Test
    void aPolicysOwnChoiceReplacesItsVersionsCharges() {
        LocalDate start = LocalDate.now().withDayOfMonth(1).minusMonths(3);
        var issued = fixtures.issueSavingsPlan(TENANT, onCharges(charge("Monthly fee", "MONTHLY", "FLAT", "900", 1, null)),
            start);
        UUID own = charge("Monthly fee", "MONTHLY", "FLAT", "100", 1, null);
        asTenant(() -> { policyCharges.assignAccountCharges(issued.policyNumber(), List.of(own)); return null; });
        fixtures.collectPremium(TENANT, issued.policyNumber(), UUID.randomUUID(), new BigDecimal("100000.00"), start);
        runMonthEnds(issued.policyNumber(), LocalDate.now());

        assertThat(entriesOf(issued.policyNumber())).filteredOn(e -> e.type() == EntryType.POLICY_FEE).hasSize(3)
            .allSatisfy(e -> assertThat(e.amount()).isEqualByComparingTo("-100.00"));
    }

    @Test
    void aVersionTakesAccountChargesOrRowsOfItsOwnNotBoth() {
        UUID fee = charge("Monthly fee", "MONTHLY", "FLAT", "500", 1, null);
        assertThatThrownBy(() -> fixtures.issueSavingsPlan(TENANT,
                AccumulationTestFixtures.SAVINGS.withAccountCharges(List.of(fee)), LocalDate.now()))
            .hasMessageContaining("not both");
        UUID usd = asTenant(() -> chargeApi.create("Dollar fee " + UUID.randomUUID().toString().substring(0, 6), null,
            "MONTHLY", "FLAT", new BigDecimal("5"), "USD", "finance-one").chargeId());
        assertThatThrownBy(() -> fixtures.issueSavingsPlan(TENANT, onCharges(usd), LocalDate.now()))
            .hasMessageContaining("is in USD");
        asTenant(() -> chargeApi.setActive(fee, false));
        assertThatThrownBy(() -> fixtures.issueSavingsPlan(TENANT, onCharges(fee), LocalDate.now()))
            .hasMessageContaining("no longer offered");
    }

    @Test
    void aWithdrawalFeeComesOutOfWhatIsLeftAndCountsAgainstTheMinimum() {
        String policy = fundedOn(charge("Withdrawal fee", "WITHDRAWAL", "PERCENT", "1"));
        var withdrawal = asTenant(() -> api.requestWithdrawal(policy, new BigDecimal("10000.00"), "+255700000001", "csr-one"));
        asTenant(() -> api.approveWithdrawal(withdrawal.withdrawalId(), "finance-two"));

        List<LedgerEntryView> entries = entriesOf(policy);
        // The customer is paid the 10,000 asked for; the 100 fee comes off the balance left.
        assertThat(entries).filteredOn(e -> e.type() == EntryType.WITHDRAWAL)
            .singleElement().satisfies(e -> assertThat(e.amount()).isEqualByComparingTo("-10000.00"));
        assertThat(entries).filteredOn(e -> e.type() == EntryType.POLICY_FEE)
            .singleElement().satisfies(e -> assertThat(e.amount()).isEqualByComparingTo("-100.00"));

        // A second account (the first's withdrawal is in flight until paid): 100,000 held, 50,000 the floor -- 49,900
        // would cross it once its 499 fee is counted, and the most is what leaves room for its own fee.
        String another = fundedOn(charge("Withdrawal fee", "WITHDRAWAL", "PERCENT", "1"));
        assertThatThrownBy(() -> asTenant(() -> api.requestWithdrawal(another, new BigDecimal("49900.00"), "+255700000001",
                "csr-one")))
            .isInstanceOf(AccumulationStateException.class)
            .hasMessageContaining("and its fee of 499.00")
            .hasMessageContaining("The most that can be withdrawn is 49504.95");
    }
}

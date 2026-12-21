package tz.co.nlolo.lifeplatform.accumulation;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.TenantContext;
import tz.co.nlolo.lifeplatform.accumulation.api.*;
import tz.co.nlolo.lifeplatform.accumulation.application.AccumulationApiImpl;
import tz.co.nlolo.lifeplatform.accumulation.application.DepositInterest;
import tz.co.nlolo.lifeplatform.accumulation.application.Deposits;
import tz.co.nlolo.lifeplatform.benefitpayout.api.BenefitPayoutApi;
import tz.co.nlolo.lifeplatform.billing.api.BillingApi;
import tz.co.nlolo.lifeplatform.policy.api.PolicyApi;
import tz.co.nlolo.lifeplatform.policy.api.PolicyStatus;
import tz.co.nlolo.lifeplatform.product.api.DepositPlan;
import tz.co.nlolo.lifeplatform.product.api.DepositRateRow;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The user's fixed-term deposit, end to end: the deposit opens its term at the grid's rate, nothing
 * moves during it, every early exit pays interest by the day once, and at maturity it is reinvested
 * at the rate then in force, paid to the number it came from, or kept for a payee.
 */
@Testcontainers
@SpringBootTest(classes = Application.class)
@Import(AccumulationTestFixtures.class)
class DepositLifecycleIntegrationTest {

    @Container
    static PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    static WireMockServer wireMock;

    @DynamicPropertySource
    static void mobileMoneyProperties(DynamicPropertyRegistry registry) {
        registry.add("mobile-money.base-url", () -> wireMock.baseUrl());
    }

    @BeforeAll
    static void startGatewayAndApplyMigrations() throws Exception {
        wireMock = new WireMockServer(options().dynamicPort());
        wireMock.start();
        MigrationTestSupport.applyMigration(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(),
            DepositTestMigrations.ALL);
        // The message a maturity redirect sends (finding 146) is recorded in communication's tables.
        MigrationTestSupport.applyMigration(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(),
            DepositTestMigrations.COMMUNICATION);
    }

    @AfterAll
    static void stopGateway() {
        wireMock.stop();
    }

    @BeforeEach
    void gatewayAccepts() {
        wireMock.resetAll();
        wireMock.stubFor(post(urlPathEqualTo("/disburse")).willReturn(okJson(
            "{\"status\":\"ACCEPTED\",\"gatewayReference\":\"GW-OK\"}")));
        wireMock.stubFor(post(urlPathEqualTo("/collect")).willReturn(okJson(
            "{\"status\":\"ACCEPTED\",\"gatewayReference\":\"GW-OK\"}")));
    }

    private void forceTheGatewayToDecline() {
        wireMock.resetAll();
        wireMock.stubFor(post(urlPathEqualTo("/disburse")).willReturn(okJson(
            "{\"status\":\"REJECTED\",\"reason\":\"INSUFFICIENT_FLOAT\"}")));
    }

    private static final UUID TENANT = UUID.randomUUID();
    private static final BigDecimal MILLION = new BigDecimal("1000000.00");
    @Autowired private AccumulationTestFixtures fixtures;
    @Autowired private AccumulationApiImpl api;
    @Autowired private Deposits deposits;
    @Autowired private PolicyApi policyApi;
    @Autowired private BenefitPayoutApi benefitPayoutApi;
    @Autowired private BillingApi billingApi;
    @Autowired private JdbcTemplate jdbc;

    private <T> T asTenant(java.util.function.Supplier<T> work) {
        TenantContext.set(TENANT);
        try { return work.get(); } finally { TenantContext.clear(); }
    }
    private DepositView deposit(String p) { return asTenant(() -> api.findDeposit(p)).orElseThrow(); }
    private List<LedgerEntryView> entriesOf(String p) { return asTenant(() -> api.entries(p)); }
    private static String key() { return UUID.randomUUID().toString(); }

    /** A deposit commenced and paid on {@code paidOn}. */
    private String paidDeposit(BigDecimal amount, int term, LocalDate paidOn, String payerRef) {
        var issued = fixtures.issueDeposit(TENANT, amount, term, paidOn);
        fixtures.collectDeposit(TENANT, issued.policyNumber(), UUID.randomUUID(), amount, paidOn, payerRef);
        return issued.policyNumber();
    }

    // ---- Opening and the term ------------------------------------------------------------------

    @Test
    void theDepositOpensItsFirstTermAtTheVersionsRateAndTheTermFollowsTheMoney() {
        LocalDate issued = LocalDate.now().minusDays(14);
        LocalDate paid = LocalDate.now().minusDays(10);
        var policy = fixtures.issueDeposit(TENANT, new BigDecimal("6000000.00"), 6, issued);
        fixtures.collectDeposit(TENANT, policy.policyNumber(), UUID.randomUUID(), new BigDecimal("6000000.00"), paid,
            "+255700000777");

        DepositPeriodView first = deposit(policy.policyNumber()).periods().get(0);
        assertThat(first.ratePercent()).isEqualByComparingTo("5"); // the 6,000,000 band, 6 months
        assertThat(first.principal()).isEqualByComparingTo("6000000.00");
        assertThat(first.startDate()).isEqualTo(paid);
        assertThat(first.maturityDate()).isEqualTo(paid.plusMonths(6));
        assertThat(first.status()).isEqualTo(DepositPeriodStatus.RUNNING);
        assertThat(deposit(policy.policyNumber()).defaultPayeeRef()).isEqualTo("+255700000777");
        // The money came four days after issue: the policy's term starts with it (plan R16).
        var view = asTenant(() -> policyApi.getPolicy(policy.policyNumber()));
        assertThat(view.commencementDate()).isEqualTo(paid);
        assertThat(view.maturityDate()).isEqualTo(paid.plusMonths(6));
        // One CONTRIBUTION and no allocation charge (a zero line is never written).
        assertThat(entriesOf(policy.policyNumber())).extracting(LedgerEntryView::type).containsExactly(EntryType.CONTRIBUTION);
        // Ten days of 5% on 6,000,000 over the term's days.
        long termDays = ChronoUnit.DAYS.between(paid, paid.plusMonths(6));
        assertThat(deposit(policy.policyNumber()).interestSoFar()).isEqualByComparingTo(new BigDecimal("3000000")
            .divide(BigDecimal.valueOf(termDays), 2, RoundingMode.HALF_EVEN));
    }

    /** 2026-10-09: the running term worked forward -- maturity figures, and the value if closed at each month. */
    @Test
    void theScheduleWorksTheTermForwardToMaturity() {
        LocalDate paid = LocalDate.now();
        String policy = paidDeposit(MILLION, 3, paid, "+255700000777");   // the 500,000 band, 3 months: 3%

        var schedule = deposit(policy).schedule();
        assertThat(schedule).isNotNull();
        assertThat(schedule.interestAtMaturity()).isEqualByComparingTo("30000.00");
        assertThat(schedule.amountAtMaturity()).isEqualByComparingTo("1030000.00");
        assertThat(schedule.ifClosedEarly()).hasSize(3);
        assertThat(schedule.ifClosedEarly().get(0).closedOn()).isEqualTo(paid.plusMonths(1));
        assertThat(schedule.ifClosedEarly().get(0).interest()).isEqualByComparingTo(
            DepositInterest.accrued(MILLION, new BigDecimal("3"), paid, paid.plusMonths(3), paid.plusMonths(1)));
        assertThat(schedule.ifClosedEarly().get(2)).satisfies(last -> {
            assertThat(last.closedOn()).isEqualTo(paid.plusMonths(3));
            assertThat(last.paidOut()).isEqualByComparingTo("1030000.00");
        });
    }

    @Autowired private tz.co.nlolo.lifeplatform.underwriting.api.UnderwritingApi underwritingApi;
    @Autowired private tz.co.nlolo.lifeplatform.party.api.PartyApi partyApi;

    /**
     * 2026-10-09 (the user's test case PRO-976F0E37): a deposit case issuance would refuse is refused when it is opened
     * -- paid other than once, on a term the product does not offer, or below its smallest band.
     */
    @Test
    void aDepositCaseIssuanceWouldRefuseIsRefusedWhenOpened() {
        var product = fixtures.issueDeposit(TENANT, MILLION, 3, LocalDate.now());
        UUID applicant = asTenant(() -> partyApi.registerIndividual("Deposit Applicant", LocalDate.of(1980, 1, 1),
            "+25570" + String.format("%07d", (int) (Math.random() * 9_999_999)), null, "test-agent").partyId());
        java.util.function.BiFunction<String, Integer, tz.co.nlolo.lifeplatform.underwriting.api.ProposalDetails> proposal =
            (frequency, term) -> new tz.co.nlolo.lifeplatform.underwriting.api.ProposalDetails(null, null, null, null, term,
                null, frequency, List.of());

        assertThatThrownBy(() -> asTenant(() -> underwritingApi.openCase(applicant, product.productId(),
                product.productVersionId(), new BigDecimal("3000000"), "TZS", null, proposal.apply("QUARTERLY", 3), "csr")))
            .hasMessageContaining("paid once");
        assertThatThrownBy(() -> asTenant(() -> underwritingApi.openCase(applicant, product.productId(),
                product.productVersionId(), new BigDecimal("3000000"), "TZS", null, proposal.apply("SINGLE", 9), "csr")))
            .hasMessageContaining("offers terms of");
        assertThatThrownBy(() -> asTenant(() -> underwritingApi.openCase(applicant, product.productId(),
                product.productVersionId(), new BigDecimal("1000"), "TZS", null, proposal.apply("SINGLE", 3), "csr")))
            .hasMessageContaining("below the smallest");
        // As issuance wants it: accepted.
        assertThat(asTenant(() -> underwritingApi.openCase(applicant, product.productId(), product.productVersionId(),
            new BigDecimal("3000000"), "TZS", null, proposal.apply("SINGLE", 3), "csr")).caseId()).isNotNull();
    }

    @Test
    void aCollectionThroughBillingRecordsTheNumberItCameFrom() {
        var issued = fixtures.issueDeposit(TENANT, MILLION, 3, LocalDate.now());
        UUID invoiceId = asTenant(() -> billingApi.listInvoices(issued.policyNumber(), null)).get(0).invoiceId();
        // What payment publishes when the rail confirms the collection.
        fixtures.publish(TENANT, "payment.PaymentConfirmed", Map.of(
            "paymentRequestId", UUID.randomUUID(), "idempotencyKey", "k-" + invoiceId, "sourceRef", invoiceId.toString(),
            "gatewayReference", "GW-1", "amount", Map.of("amount", "1000000.00", "currencyCode", "TZS"),
            "confirmedAt", java.time.Instant.now().toString(), "purpose", "PREMIUM", "payerRef", "+255700000555"));
        assertThat(deposit(issued.policyNumber()).defaultPayeeRef()).isEqualTo("+255700000555");
        assertThat(deposit(issued.policyNumber()).periods()).hasSize(1);
    }

    @Test
    void nothingCanBeAddedOrTakenOutDuringTheTerm() {
        String policy = paidDeposit(MILLION, 3, LocalDate.now(), "+255700000777");
        String expected = "This is a fixed-term deposit: nothing can be added or taken out until it matures on "
            + LocalDate.now().plusMonths(3);
        assertThatThrownBy(() -> asTenant(() -> api.requestTopUp(policy, new BigDecimal("1000.00"), "+2557", "staff-one")))
            .hasMessage(expected);
        assertThatThrownBy(() -> asTenant(() -> api.requestWithdrawal(policy, new BigDecimal("1000.00"), "+2557", "staff-one")))
            .hasMessage(expected);
        assertThatThrownBy(() -> asTenant(() -> api.recordTransferIn(policy, new BigDecimal("1000.00"), "NSSF", null, "fin")))
            .hasMessage(expected);
    }

    @Test
    void theMonthEndRunPostsNothingOnADeposit() {
        LocalDate paid = LocalDate.now().withDayOfMonth(1).minusMonths(2);
        String policy = paidDeposit(MILLION, 12, paid, "+255700000777");
        asTenant(() -> { api.postMonthEnds(policy, LocalDate.now()); return null; });
        assertThat(entriesOf(policy)).extracting(LedgerEntryView::type).containsExactly(EntryType.CONTRIBUTION);
    }

    // ---- Early exits ---------------------------------------------------------------------------

    @Test
    void anEarlyTerminationPaysTheDepositAndInterestByTheDayOnce() {
        LocalDate paid = LocalDate.now().minusDays(45);
        String policy = paidDeposit(MILLION, 3, paid, "+255700000777");
        BigDecimal expected = DepositInterest.accrued(MILLION, new BigDecimal("3"), paid, paid.plusMonths(3), LocalDate.now());
        var request = asTenant(() -> policyApi.requestSurrender(policy, "+255700000003", "staff-one"));
        asTenant(() -> policyApi.approveSurrender(request.surrenderRequestId(), "finance-two"));

        List<LedgerEntryView> all = entriesOf(policy);
        assertThat(all).filteredOn(e -> e.type() == EntryType.INTEREST).singleElement()
            .satisfies(e -> assertThat(e.amount()).isEqualByComparingTo(expected));
        assertThat(all.get(all.size() - 1).type()).isEqualTo(EntryType.SURRENDER);
        assertThat(all.get(all.size() - 1).amount().negate()).isEqualByComparingTo(MILLION.add(expected));
        DepositPeriodView term = deposit(policy).periods().get(0);
        assertThat(term.status()).isEqualTo(DepositPeriodStatus.TERMINATED);
        assertThat(term.interestPosted()).isEqualByComparingTo(expected);
    }

    @Test
    void aDeathIsValuedWithInterestToTheDateOfDeath() {
        LocalDate paid = LocalDate.now().minusDays(30);
        String policy = paidDeposit(MILLION, 3, paid, "+255700000777");
        LocalDate death = paid.plusDays(20);
        assertThat(asTenant(() -> api.valueAtDeath(policy, death)).accountValue())
            .isEqualByComparingTo(MILLION.add(DepositInterest.accrued(MILLION, new BigDecimal("3"), paid, paid.plusMonths(3), death)));
    }

    @Test
    void aDepositHasAScheduledMaturitySoNoMaturityClaimCanBeFiled() {
        String policy = paidDeposit(MILLION, 3, LocalDate.now(), "+255700000777");
        assertThat(asTenant(() -> benefitPayoutApi.hasScheduledMaturity(policy))).isTrue();
    }

    // ---- Maturity ------------------------------------------------------------------------------

    /** Paid three months and a day ago on a three-month term: matured yesterday or so. */
    private String maturedRecently(String payerRef) {
        return paidDeposit(MILLION, 3, LocalDate.now().minusDays(1).minusMonths(3), payerRef);
    }

    private void runMaturity(String policy) {
        asTenant(() -> { deposits.mature(policy, LocalDate.now()); return null; });
    }

    private Map<String, Object> disbursementFor(String policy) {
        return jdbc.queryForMap("SELECT purpose, payee_ref, amount, source_ref FROM payment.disbursement_instruction "
            + "WHERE source_ref LIKE ? ORDER BY source_ref DESC LIMIT 1", // ":2" sorts after ":1"
            deposit(policy).periods().get(0).periodId() + ":%");
    }

    @Test
    void withNoInstructionTheDepositIsPaidToTheNumberItCameFrom() {
        String policy = maturedRecently("+255700000777");
        runMaturity(policy);

        List<LedgerEntryView> all = entriesOf(policy);
        assertThat(all).extracting(LedgerEntryView::type)
            .containsExactly(EntryType.CONTRIBUTION, EntryType.INTEREST, EntryType.MATURITY);
        assertThat(all.get(1).amount()).isEqualByComparingTo("30000.00");
        assertThat(all.get(1).sourceRef()).isEqualTo("deposit-interest:" + deposit(policy).periods().get(0).periodId());
        assertThat(all.get(2).amount()).isEqualByComparingTo("-1030000.00");
        assertThat(asTenant(() -> api.findAccount(policy)).orElseThrow().closedReason()).isEqualTo("MATURED");
        assertThat(asTenant(() -> policyApi.getPolicy(policy)).status()).isEqualTo(PolicyStatus.MATURED);
        Map<String, Object> paid = disbursementFor(policy);
        assertThat(paid.get("purpose")).isEqualTo("DEPOSIT_MATURITY_PAYOUT");
        assertThat(paid.get("payee_ref")).isEqualTo("+255700000777");
        assertThat((BigDecimal) paid.get("amount")).isEqualByComparingTo("1030000.00");
        // Running it again moves nothing: the term no longer RUNS.
        runMaturity(policy);
        assertThat(entriesOf(policy)).hasSize(3);
    }

    @Test
    void reinvestedForANewTermAtTheRateOfTheVersionInForceAtMaturity() {
        String policy = maturedRecently("+255700000777");
        UUID productId = asTenant(() -> api.findAccount(policy)).orElseThrow().productId();
        asTenant(() -> api.recordMaturityInstruction(policy, MaturityAction.REINVEST, 6, (String) null, "staff-one", key()));
        // New rates published AFTER the first term started; the reinvestment must use them (D3, D8).
        UUID newVersion = fixtures.publishDepositVersion(TENANT, productId, AccumulationTestFixtures.grid(new String[][] {
            {"500000", "9", "10", "11"}, {"5000000.01", "4", "5", "6"}, {"10000000.01", "5", "6", "7"}, {"20000000.01", "6", "7", "8"}}));
        runMaturity(policy);

        DepositView d = deposit(policy);
        assertThat(d.periods()).hasSize(2);
        DepositPeriodView first = d.periods().get(0);
        DepositPeriodView second = d.periods().get(1);
        assertThat(first.status()).isEqualTo(DepositPeriodStatus.MATURED);
        assertThat(second.principal()).isEqualByComparingTo("1030000.00"); // the deposit plus its interest (D6)
        assertThat(second.termMonths()).isEqualTo(6);
        assertThat(second.ratePercent()).isEqualByComparingTo("10");
        assertThat(second.rateVersionId()).isEqualTo(newVersion);
        assertThat(second.startDate()).isEqualTo(first.maturityDate());
        // The policy's term grew by six months from the same commencement (plan R16).
        var view = asTenant(() -> policyApi.getPolicy(policy));
        assertThat(view.policyTermMonths()).isEqualTo(9);
        assertThat(view.maturityDate()).isEqualTo(second.maturityDate()).isEqualTo(view.commencementDate().plusMonths(9));
        assertThat(view.status()).isEqualTo(PolicyStatus.ACTIVE);
    }

    @Test
    void aReinvestmentForATermNoLongerOfferedIsPaidOutAndSaysWhy() {
        String policy = maturedRecently("+255700000777");
        UUID productId = asTenant(() -> api.findAccount(policy)).orElseThrow().productId();
        asTenant(() -> api.recordMaturityInstruction(policy, MaturityAction.REINVEST, 12, (String) null, "staff-one", key()));
        fixtures.publishDepositVersion(TENANT, productId, new DepositPlan(List.of(
            new DepositRateRow(new BigDecimal("500000"), 3, new BigDecimal("3")))));
        runMaturity(policy);
        List<LedgerEntryView> all = entriesOf(policy);
        assertThat(all.get(all.size() - 1).type()).isEqualTo(EntryType.MATURITY);
        assertThat(all.get(all.size() - 1).reason()).contains("no longer offered");
    }

    @Test
    void withNoNumberTheMoneyWaitsForStaffToRecordAPayee() {
        String policy = maturedRecently(null);
        runMaturity(policy);
        assertThat(deposit(policy).awaitingPayee()).isTrue();
        assertThat(asTenant(() -> api.findAccount(policy)).orElseThrow().balance()).isEqualByComparingTo("1030000.00");
        assertThat(asTenant(() -> api.listAwaitingPayee())).extracting(AwaitingPayeeView::policyNumber).contains(policy);

        asTenant(() -> api.payOutMaturedDeposit(policy, "+255700000888", "finance-one", key()));
        assertThat(deposit(policy).awaitingPayee()).isFalse();
        assertThat(disbursementFor(policy).get("payee_ref")).isEqualTo("+255700000888");
        assertThat(asTenant(() -> policyApi.getPolicy(policy)).status()).isEqualTo(PolicyStatus.MATURED);
        assertThat(asTenant(() -> api.listAwaitingPayee())).extracting(AwaitingPayeeView::policyNumber).doesNotContain(policy);
    }

    @Test
    void aFailedMaturityPaymentPutsTheMoneyBackAndWaitsForAPayee() {
        forceTheGatewayToDecline();
        String policy = maturedRecently("+255700000777");
        runMaturity(policy);
        List<LedgerEntryView> all = entriesOf(policy);
        assertThat(all.get(all.size() - 1).type()).isEqualTo(EntryType.REVERSAL);
        assertThat(deposit(policy).awaitingPayee()).isTrue();
        // The second attempt has its own reference, so the ledger's once-only index lets it through.
        gatewayAccepts();
        asTenant(() -> api.payOutMaturedDeposit(policy, "+255700000999", "finance-one", key()));
        assertThat((String) disbursementFor(policy).get("source_ref")).endsWith(":2");
    }

    @Autowired private tz.co.nlolo.lifeplatform.policyloan.api.PolicyLoanApi policyLoanApi;

    /**
     * 2026-11-07, the user: fixed deposits may lend, and a maturity repays the loan first (E7). Only the rest is paid --
     * and a retry after a failed payment pays the rest again, never the whole deposit: the netting is keyed on the
     * period, not the attempt.
     */
    @Test
    void aMaturityRepaysTheLoanFirstAndARetryPaysOnlyTheRest() {
        // Maturing tomorrow, so it is in force today and can be lent against.
        String policy = paidDeposit(MILLION, 3, LocalDate.now().plusDays(1).minusMonths(3), "+255700000777");
        var loanId = asTenant(() -> {
            var loan = policyLoanApi.originateLoan(policy, new BigDecimal("400000"), "TZS", "+255700000555", "service-1");
            policyLoanApi.approvePayout(loan.loanId(), "finance-2");
            return loan.loanId();
        });
        assertThat(asTenant(() -> policyLoanApi.getLoan(loanId)).status())
            .isEqualTo(tz.co.nlolo.lifeplatform.policyloan.api.LoanStatus.DISBURSED);

        forceTheGatewayToDecline();
        asTenant(() -> { deposits.mature(policy, LocalDate.now().plusDays(1)); return null; });
        // The loan is repaid out of the maturity, even though this first payment failed.
        assertThat(asTenant(() -> policyLoanApi.getLoan(loanId)).status())
            .isEqualTo(tz.co.nlolo.lifeplatform.policyloan.api.LoanStatus.SETTLED);
        BigDecimal firstAsked = (BigDecimal) disbursementFor(policy).get("amount");

        gatewayAccepts();
        asTenant(() -> api.payOutMaturedDeposit(policy, "+255700000999", "finance-one", key()));
        Map<String, Object> retry = disbursementFor(policy);
        assertThat((String) retry.get("source_ref")).endsWith(":2");
        assertThat((BigDecimal) retry.get("amount")).as("the retry pays the rest again, not the whole deposit")
            .isEqualByComparingTo(firstAsked);
        // The deposit with its interest, less the 400,000 the loan owed.
        assertThat(firstAsked).isEqualByComparingTo("630000.00");
    }

    @Test
    void anInstructionCanBeChangedUntilMaturityAndTheHistoryIsKept() {
        String policy = paidDeposit(MILLION, 3, LocalDate.now(), "+255700000777");
        asTenant(() -> api.recordMaturityInstruction(policy, MaturityAction.REINVEST, 6, (String) null, "staff-one", key()));
        asTenant(() -> api.recordMaturityInstruction(policy, MaturityAction.PAY_OUT, null, "+255700000123", "staff-two", key()));
        assertThat(deposit(policy).instruction().action()).isEqualTo(MaturityAction.PAY_OUT);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accumulation.maturity_instruction WHERE policy_number = ?",
            Integer.class, policy)).isEqualTo(2);
        // Finding 146 (2026-11-12): naming where the maturity is paid tells the client at once, on their number on record.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM communication.notification_dispatch WHERE policy_number = ?"
            + " AND template_key = 'MATURITY_PAYOUT_REDIRECTED'", Integer.class, policy)).isEqualTo(1);
        assertThatThrownBy(() -> asTenant(() -> api.recordMaturityInstruction(policy, MaturityAction.REINVEST, 9, (String) null, "s", key())))
            .hasMessageContaining("offers terms of [3, 6, 12] months");
    }

    // ---- Brought across at migration (2026-12-21, savings review answer 2) --------------------------------------------

    @Test
    void aMigratedDepositKeepsItsOriginalStartRateAndInterestSoFar() {
        LocalDate started = LocalDate.now().minusMonths(4);
        var issued = fixtures.issueDeposit(TENANT, MILLION, 12, LocalDate.now(),
            tz.co.nlolo.lifeplatform.policy.api.IssuanceBasis.MIGRATION);
        String policy = issued.policyNumber();

        // 6.5% is not on the grid (5% for this band and term): the old contract's rate is what the customer was promised.
        asTenant(() -> api.bringBalanceAcross(policy, MILLION, "OLD-FD-9", started, new BigDecimal("6.5"), "migration-clerk"));

        DepositPeriodView term = deposit(policy).periods().get(0);
        assertThat(term.startDate()).isEqualTo(started);
        assertThat(term.maturityDate()).isEqualTo(started.plusMonths(12));
        assertThat(term.ratePercent()).isEqualByComparingTo("6.5");
        assertThat(term.principal()).isEqualByComparingTo(MILLION);
        // Paid at maturity to the policyholder's own number, not left waiting for a payee.
        assertThat(deposit(policy).defaultPayeeRef()).startsWith("+25571600");
        assertThat(deposit(policy).interestSoFar())
            .isEqualByComparingTo(DepositInterest.accrued(MILLION, new BigDecimal("6.5"), started, started.plusMonths(12),
                LocalDate.now()));
        assertThat(deposit(policy).interestSoFar()).isPositive();
        var view = asTenant(() -> policyApi.getPolicy(policy));
        assertThat(view.commencementDate()).isEqualTo(started);
        assertThat(view.maturityDate()).isEqualTo(started.plusMonths(12));
        // One opening entry, posted today, no charge.
        assertThat(entriesOf(policy)).extracting(LedgerEntryView::type).containsExactly(EntryType.OPENING_BALANCE);
        assertThat(entriesOf(policy).get(0).effectiveDate()).isEqualTo(LocalDate.now());
    }

    @Test
    void aMigratedDepositsUnpaidOpeningPremiumIsWaivedWhenItsMoneyComesAcross() {
        var issued = fixtures.issueDeposit(TENANT, MILLION, 6, LocalDate.now(),
            tz.co.nlolo.lifeplatform.policy.api.IssuanceBasis.MIGRATION);
        String policy = issued.policyNumber();
        assertThat(asTenant(() -> billingApi.listInvoices(policy, null)))
            .extracting(i -> i.status().name()).doesNotContain("WAIVED").isNotEmpty();

        asTenant(() -> api.bringBalanceAcross(policy, MILLION, "OLD-FD-10", LocalDate.now().minusMonths(1),
            new BigDecimal("4"), "migration-clerk"));

        assertThat(asTenant(() -> billingApi.listInvoices(policy, null)))
            .allSatisfy(i -> assertThat(i.status().name()).isEqualTo("WAIVED"));
    }

    @Test
    void aMigratedDepositNeedsItsStartAndRateAndMustNotHaveMatured() {
        var issued = fixtures.issueDeposit(TENANT, MILLION, 3, LocalDate.now(),
            tz.co.nlolo.lifeplatform.policy.api.IssuanceBasis.MIGRATION);
        String policy = issued.policyNumber();
        assertThatThrownBy(() -> asTenant(() -> api.bringBalanceAcross(policy, MILLION, "OLD-FD-11", null,
            new BigDecimal("3"), "c"))).hasMessageContaining("the day it started");
        assertThatThrownBy(() -> asTenant(() -> api.bringBalanceAcross(policy, MILLION, "OLD-FD-11",
            LocalDate.now().minusMonths(1), null, "c"))).hasMessageContaining("rate for the term");
        assertThatThrownBy(() -> asTenant(() -> api.bringBalanceAcross(policy, MILLION, "OLD-FD-11",
            LocalDate.now().minusMonths(4), new BigDecimal("3"), "c"))).hasMessageContaining("matured on");
        assertThatThrownBy(() -> asTenant(() -> api.bringBalanceAcross(policy, MILLION, "OLD-FD-11",
            LocalDate.now().plusDays(1), new BigDecimal("3"), "c"))).hasMessageContaining("after today");
        // Nothing posted by any refusal.
        assertThat(entriesOf(policy)).isEmpty();
        assertThat(deposit(policy).periods()).isEmpty();
    }

    @Test
    void aDepositPaidAsNewMoneyHasNothingToBringAcross() {
        var issued = fixtures.issueDeposit(TENANT, MILLION, 6, LocalDate.now(),
            tz.co.nlolo.lifeplatform.policy.api.IssuanceBasis.MIGRATION);
        fixtures.collectDeposit(TENANT, issued.policyNumber(), UUID.randomUUID(), MILLION, LocalDate.now(), null);
        assertThatThrownBy(() -> asTenant(() -> api.bringBalanceAcross(issued.policyNumber(), MILLION, "OLD-FD-12",
            LocalDate.now().minusMonths(1), new BigDecimal("4"), "c"))).hasMessageContaining("already has its term");
    }
}

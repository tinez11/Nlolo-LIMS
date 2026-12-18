package tz.co.nlolo.lifeplatform.policyloan;

import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.DomainEventEnvelope;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.TenantContext;
import tz.co.nlolo.lifeplatform.payment.api.ReceiptMethod;
import tz.co.nlolo.lifeplatform.payment.api.ReceiptRefusedException;
import tz.co.nlolo.lifeplatform.payment.api.ReceiptView;
import tz.co.nlolo.lifeplatform.payment.application.Receipts;
import tz.co.nlolo.lifeplatform.party.api.PartyApi;
import tz.co.nlolo.lifeplatform.party.api.PartyView;
import tz.co.nlolo.lifeplatform.policy.api.PolicyApi;
import tz.co.nlolo.lifeplatform.policy.domain.PolicyAccount;
import tz.co.nlolo.lifeplatform.policy.infrastructure.PolicyAccountRepository;
import tz.co.nlolo.lifeplatform.policyloan.api.*;
import tz.co.nlolo.lifeplatform.policyloan.domain.LoanTransaction;
import tz.co.nlolo.lifeplatform.policyloan.infrastructure.LoanTransactionRepository;
import tz.co.nlolo.lifeplatform.product.api.*;
import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tz.co.nlolo.lifeplatform.ProductFilingFixture.ANY_FILING;

/**
 * Task 6, Step 6 -- the real end-to-end proof that policyloan's disbursement loop is actually
 * closed: {@code policyLoanApi.originateLoan} (real API) -> {@code policyloan.LoanDisbursementRequested}
 * (real event) -> {@code payment.PaymentRequestListener} (real listener) -> the mobile-money
 * gateway (in-process WireMock stand-in, same pattern as
 * {@code MobileMoneyGatewayAdapterTest}/{@code PaymentRequestListenerIntegrationTest}) ->
 * {@code payment.DisbursementCompleted}/{@code DisbursementFailed} (real event) ->
 * {@code policyloan.application.PaymentEventListener} (Task 6's new listener) ->
 * {@code PolicyLoanApi.markDisbursed}/{@code markDisbursementFailed}. No test in this class ever
 * calls {@code markDisbursed}/{@code markDisbursementFailed} directly.
 *
 * <p>{@code @TransactionalEventListener(phase = AFTER_COMMIT)} chains are synchronous, same-thread:
 * {@code originateLoan}'s own {@code @Transactional} commits when the method returns (before
 * control comes back to this test), firing payment's listener synchronously; that listener's own
 * REQUIRES_NEW transactions (record request, call the gateway, complete-or-fail) commit and fire
 * policyloan's listener synchronously in turn, before the gateway call even returns to
 * {@code originateLoan}'s caller. The whole chain is therefore complete by the time
 * {@code originateLoan} returns -- no {@code await()}/sleep anywhere in this class.
 */
@Testcontainers
@SpringBootTest(classes = Application.class)
class LoanDisbursementEndToEndTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    static WireMockServer wireMock;

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @DynamicPropertySource
    static void mobileMoneyProperties(DynamicPropertyRegistry registry) {
        registry.add("mobile-money.base-url", () -> wireMock.baseUrl());
    }

    @BeforeAll
    static void startGatewayAndApplyMigrations() throws Exception {
        wireMock = new WireMockServer(options().dynamicPort());
        wireMock.start();
        // Base list mirrors PolicyLoanContractTest's own migration list, plus payment/V1 and
        // payment/V2 -- this is the one test class in the suite that needs the FULL chain's
        // schema (policyloan, policy, AND payment) live at once.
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
            "db-migrations/benefitpayout/V1__create_benefitpayout_schema.sql",
            "db-migrations/benefitpayout/V2__annuity_streams.sql",
            "db-migrations/benefitpayout/V3__withholding.sql",
            "db-migrations/benefitpayout/V4__withholding_rule_end.sql", "db-migrations/benefitpayout/V6__acted_alone.sql", "db-migrations/benefitpayout/V7__pays_beneficiary.sql",
            "db-migrations/accumulation/V1__create_accumulation_schema.sql",
            "db-migrations/accumulation/V6__withdrawal_payout_route.sql",
            "db-migrations/accumulation/V9__withdrawal_rejection.sql", "db-migrations/accumulation/V10__acted_alone.sql",
            "db-migrations/accumulation/V7__top_up_methods.sql",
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
            "db-migrations/policyloan/V1__create_policyloan_schema.sql",
            "db-migrations/policyloan/V3__money_check_constraints.sql",
            "db-migrations/policyloan/V4__persist_reservation_id.sql",
            "db-migrations/policyloan/V5__loan_interest_accrual.sql",
            "db-migrations/policyloan/V7__q4_2026_partitions.sql",
            "db-migrations/policyloan/V8__interest_month_published.sql",
            "db-migrations/policyloan/V9__payout_approval.sql",
            "db-migrations/audit/V1__create_audit_schema.sql",
            "db-migrations/audit/V2__rls_fail_closed.sql",
            "db-migrations/audit/V3__q4_2026_partitions.sql",
            "db-migrations/payment/V1__create_payment_schema.sql",
            "db-migrations/payment/V16__payment_policy_number.sql",
            "db-migrations/payment/V2__grants_rls_money_checks_version_and_tenant_scoped_registries.sql",
            "db-migrations/payment/V6__disbursement_method.sql",
            "db-migrations/payment/V7__q4_2026_partitions.sql",
            "db-migrations/payment/V8__benefit_payout_purposes.sql",
            "db-migrations/payment/V9__account_purposes.sql",
            "db-migrations/payment/V17__manual_receipts.sql",
            "db-migrations/payment/V18__payout_routes.sql",
            "db-migrations/payment/V19__top_up_one_person.sql", "db-migrations/payment/V20__premium_refund_purpose.sql", "db-migrations/payment/V21__acted_alone.sql",
            "db-migrations/payment/V22__loan_repayment_purpose.sql",
            "db-migrations/payment/V23__balance_withdrawal_purpose.sql",
            "db-migrations/payment/V24__reversed_status.sql",
            "db-migrations/payment/V25__deposit_purpose.sql", "db-migrations/payment/V26__receipt_number.sql", "db-migrations/payment/V27__reinsurance_settlement_purpose.sql");
    }

    @AfterAll
    static void stopGateway() { wireMock.stop(); }

    @Autowired private PartyApi partyApi;
    @Autowired private ProductApi productApi;
    @Autowired private PolicyApi policyApi;
    @Autowired private PolicyLoanApi policyLoanApi;
    @Autowired private PolicyAccountRepository policyAccountRepository;
    @Autowired private LoanTransactionRepository loanTransactionRepository;
    @Autowired private org.springframework.context.ApplicationEventPublisher eventPublisher;
    @Autowired private Receipts receipts;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;

    @AfterEach
    void resetAfterEach() {
        TenantContext.clear();
        wireMock.resetAll();
    }

    /** Mirrors PolicyLoanApiIntegrationTest.issuePolicyWithCashValue exactly. */
    private String issuePolicyWithCashValue(UUID tenantId, BigDecimal cashValue, String productCode) throws Exception {
        TenantContext.set(tenantId);
        PartyView applicant = partyApi.registerIndividual("E2E Loan Applicant", LocalDate.of(1990, 1, 1),
            "+255713099" + Math.abs(productCode.hashCode() % 1000), null, "test-agent");
        ProductSummaryView product = productApi.createProduct(productCode, "E2E Loan Product", ProductCategory.TERM_LIFE, "TZS", "actuary");
        productApi.publishVersion(product.productId(), IfrsMeasurementModel.PAA, LocalDate.now(), null,
            List.of(new ProductApi.RatingFactorInput(FactorType.AGE, "30-39", BigDecimal.ONE, 30, 39),
                    new ProductApi.RatingFactorInput(FactorType.SUM_ASSURED_BAND, "LOW", BigDecimal.ONE)),
            List.of(new ProductApi.BenefitInput(BenefitType.DEATH, BenefitCalculationMethod.SUM_ASSURED)), null, ANY_FILING, "actuary");
        ProductSnapshotView snapshot = productApi.getActiveSnapshot(product.productId(), LocalDate.now());
        PolicyApi.IssueRequest request = new PolicyApi.IssueRequest(applicant.partyId(), product.productId(), snapshot.productVersionId(),
            cashValue, "TZS", new BigDecimal("50000.00"), "TZS", "MONTHLY", null, List.of(), "E2E loan test issuance");
        String policyNumber = policyApi.issuePolicy(UUID.randomUUID(), request, "test-staff").policyNumber();
        // Cover starts with the first premium. This fixture needs a policy on risk.
        policyApi.activateOnFirstPremium(policyNumber);

        try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             PreparedStatement statement = connection.prepareStatement("UPDATE policy.policy_account SET cash_value_amount = ? WHERE policy_number = ?")) {
            statement.setBigDecimal(1, cashValue);
            statement.setString(2, policyNumber);
            assertThat(statement.executeUpdate())
                .as("cash-value seed for %s must update exactly one policy_account row", policyNumber)
                .isEqualTo(1);
        }
        return policyNumber;
    }

    private BigDecimal encumbranceOf(String policyNumber) {
        return policyAccountRepository.findById(policyNumber)
            .map(PolicyAccount::getLoanEncumbranceAmount)
            .orElseThrow(() -> new AssertionError("Expected a policy_account row for " + policyNumber));
    }

    /** A 500,000 loan taken and paid out through the real gateway chain, its tenant left set on this thread. */
    private LoanView disbursedLoan(UUID tenantId, String productCode) throws Exception {
        String policyNumber = issuePolicyWithCashValue(tenantId, new BigDecimal("1000000"), productCode);
        TenantContext.set(tenantId);
        wireMock.stubFor(post(urlPathEqualTo("/disburse")).willReturn(okJson(
            "{\"status\":\"ACCEPTED\",\"gatewayReference\":\"MM-" + productCode + "\"}")));
        LoanView originated = policyLoanApi.originateLoan(policyNumber, new BigDecimal("500000"), "TZS", "MPESA-0712345678", "test-agent");
        policyLoanApi.approvePayout(originated.loanId(), "approver"); // money movement step 4: a second person releases the payout
        assertThat(policyLoanApi.getLoan(originated.loanId()).status()).isEqualTo(LoanStatus.DISBURSED);
        return originated;
    }

    /** Publishes as payment would: inside a committed transaction, so AFTER_COMMIT listeners run. */
    private void publishAfterCommit(UUID tenantId, String eventType, Map<String, Object> payload) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
            eventPublisher.publishEvent(DomainEventEnvelope.of(eventType, tenantId, payload)));
    }

    @Test
    void aConfirmedLoanRepaymentFromPaymentReducesTheLoan() throws Exception {
        UUID tenantId = UUID.randomUUID();
        LoanView loan = disbursedLoan(tenantId, "LOAN-E2E-REPAY-1");
        UUID paymentId = UUID.randomUUID();
        publishAfterCommit(tenantId, "payment.PaymentConfirmed", Map.of(
            "paymentRequestId", paymentId, "idempotencyKey", "k-" + paymentId, "sourceRef", loan.loanId().toString(),
            "gatewayReference", "SLIP-77", "amount", Map.of("amount", "100000.00", "currencyCode", "TZS"),
            "confirmedAt", Instant.now().toString(), "purpose", "LOAN_REPAYMENT", "method", "CASH",
            "approvedBy", "finance-2"));

        TenantContext.set(tenantId);
        LoanView after = policyLoanApi.getLoan(loan.loanId());
        assertThat(after.status()).isEqualTo(LoanStatus.REPAYING);
        assertThat(after.outstandingBalance()).isEqualByComparingTo("400000");
    }

    /** Money movement step 1: a cash deposit For: Loan counts only once a second person confirms it. */
    @Test
    void aCashDepositForALoanRepaysItOnlyOnceASecondPersonConfirmsIt() throws Exception {
        UUID tenantId = UUID.randomUUID();
        LoanView loan = disbursedLoan(tenantId, "LOAN-E2E-DEPOSIT-1");
        TenantContext.set(tenantId);
        ReceiptView recorded = receipts.record(new Receipts.NewReceipt(null, loan.loanId(), ReceiptMethod.CASH, "CR-9001",
            new BigDecimal("100000"), LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam")), "Asha", null, null),
            "finance-1");

        assertThat(recorded.purpose()).isEqualTo("LOAN_REPAYMENT");
        assertThat(recorded.loanId()).isEqualTo(loan.loanId());
        assertThat(recorded.invoiceId()).isNull();
        TenantContext.set(tenantId);
        assertThat(policyLoanApi.getLoan(loan.loanId()).status()).as("recorded is not paid").isEqualTo(LoanStatus.DISBURSED);

        TenantContext.set(tenantId);
        receipts.approve(recorded.receiptId(), "finance-2");

        TenantContext.set(tenantId);
        LoanView after = policyLoanApi.getLoan(loan.loanId());
        assertThat(after.status()).isEqualTo(LoanStatus.REPAYING);
        assertThat(after.outstandingBalance()).isEqualByComparingTo("400000");
    }

    @Test
    void aDepositForMoreThanTheLoanOwesIsRefusedAndSoIsOneOnTopOfAWaitingDeposit() throws Exception {
        UUID tenantId = UUID.randomUUID();
        LoanView loan = disbursedLoan(tenantId, "LOAN-E2E-DEPOSIT-2");
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam"));
        TenantContext.set(tenantId);
        assertThatThrownBy(() -> receipts.record(new Receipts.NewReceipt(null, loan.loanId(), ReceiptMethod.CASH,
            "CR-9002", new BigDecimal("600000"), today, null, null, null), "finance-1"))
            .isInstanceOf(ReceiptRefusedException.class)
            .hasMessageContaining("500000");

        TenantContext.set(tenantId);
        receipts.record(new Receipts.NewReceipt(null, loan.loanId(), ReceiptMethod.CASH, "CR-9003",
            new BigDecimal("300000"), today, null, null, null), "finance-1");
        TenantContext.set(tenantId);
        assertThatThrownBy(() -> receipts.record(new Receipts.NewReceipt(null, loan.loanId(), ReceiptMethod.CASH,
            "CR-9004", new BigDecimal("300000"), today, null, null, null), "finance-1"))
            .isInstanceOf(ReceiptRefusedException.class)
            .hasMessageContaining("already waiting");
    }

    @Test
    void aDepositNamingBothAnInvoiceAndALoanOrNeitherIsRefused() {
        TenantContext.set(UUID.randomUUID());
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam"));
        assertThatThrownBy(() -> receipts.record(new Receipts.NewReceipt(UUID.randomUUID(), UUID.randomUUID(),
            ReceiptMethod.CASH, "CR-9005", BigDecimal.TEN, today, null, null, null), "finance-1"))
            .isInstanceOf(ReceiptRefusedException.class);
        assertThatThrownBy(() -> receipts.record(new Receipts.NewReceipt(null, null,
            ReceiptMethod.CASH, "CR-9006", BigDecimal.TEN, today, null, null, null), "finance-1"))
            .isInstanceOf(ReceiptRefusedException.class);
    }

    @Test
    void aPremiumConfirmationIsNotMistakenForALoanRepayment() throws Exception {
        UUID tenantId = UUID.randomUUID();
        LoanView loan = disbursedLoan(tenantId, "LOAN-E2E-REPAY-2");
        publishAfterCommit(tenantId, "payment.PaymentConfirmed", Map.of(
            "paymentRequestId", UUID.randomUUID(), "idempotencyKey", "k-prem", "sourceRef", loan.loanId().toString(),
            "gatewayReference", "X", "amount", Map.of("amount", "100000.00", "currencyCode", "TZS"),
            "confirmedAt", Instant.now().toString(), "purpose", "PREMIUM"));

        TenantContext.set(tenantId);
        assertThat(policyLoanApi.getLoan(loan.loanId()).status()).isEqualTo(LoanStatus.DISBURSED);
    }

    @Test
    void originateLoanRunsTheRealChainThroughToDisbursedWithTheGatewaysOwnReference() throws Exception {
        UUID tenantId = UUID.randomUUID();
        String policyNumber = issuePolicyWithCashValue(tenantId, new BigDecimal("1000000"), "LOAN-E2E-SUCCESS");
        TenantContext.set(tenantId);

        wireMock.stubFor(post(urlPathEqualTo("/disburse")).willReturn(okJson(
            "{\"status\":\"ACCEPTED\",\"gatewayReference\":\"MM-E2E-SUCCESS\"}")));

        // 1. Originate over the real API -- the loan waits for its payout to be approved
        // (money movement step 4); a second person then releases it. That view legitimately rests
        // at DISBURSEMENT_REQUESTED, because it is built from the in-memory entity at the end of
        // approvePayout's own method body, before its transaction (and therefore the AFTER_COMMIT
        // chain) has committed.
        LoanView originated = policyLoanApi.originateLoan(policyNumber, new BigDecimal("500000"), "TZS", "MPESA-0712345678", "test-agent");
        assertThat(originated.status()).isEqualTo(LoanStatus.AWAITING_PAYOUT_APPROVAL);
        wireMock.verify(exactly(0), postRequestedFor(urlPathEqualTo("/disburse")));
        LoanView released = policyLoanApi.approvePayout(originated.loanId(), "approver");
        assertThat(released.status()).isEqualTo(LoanStatus.DISBURSEMENT_REQUESTED);

        // 2. By the time approvePayout has RETURNED, the whole chain (policyloan -> event ->
        // payment -> gateway -> event -> policyloan) has already run synchronously and
        // committed. No markDisbursed call anywhere in this test.
        LoanView reloaded = policyLoanApi.getLoan(originated.loanId());
        assertThat(reloaded.status()).isEqualTo(LoanStatus.DISBURSED);

        List<LoanTransaction> transactions = loanTransactionRepository.findByLoanIdOrderByOccurredAt(originated.loanId());
        LoanTransaction disbursement = transactions.stream()
            .filter(t -> "DISBURSEMENT".equals(t.getTransactionType()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Expected a DISBURSEMENT loan_transaction row for " + originated.loanId()));
        // The load-bearing proof that the REAL gateway ran (not a stand-in reference): the
        // reference on the ledger row is the stub's own gatewayReference.
        assertThat(disbursement.getReference()).isEqualTo("MM-E2E-SUCCESS");

        wireMock.verify(exactly(1), postRequestedFor(urlPathEqualTo("/disburse")));
    }

    @Test
    void aRejectedDisbursementReleasesTheEncumbranceBackToItsNonZeroPreOriginationValue() throws Exception {
        UUID tenantId = UUID.randomUUID();
        String policyNumber = issuePolicyWithCashValue(tenantId, new BigDecimal("2000000"), "LOAN-E2E-FAILURE");
        TenantContext.set(tenantId);

        // First loan: accepted, so this policy's encumbrance is genuinely non-zero BEFORE the
        // loan under test is even originated -- this is what makes the "encumbrance returns to
        // its pre-origination value" assertion below non-vacuous. An always-zero
        // decreaseEncumbrance (or one that resets rather than subtracts) would fail this test,
        // whereas it would trivially "pass" against a policy that started at zero.
        wireMock.stubFor(post(urlPathEqualTo("/disburse")).willReturn(okJson(
            "{\"status\":\"ACCEPTED\",\"gatewayReference\":\"MM-E2E-FIRST-LOAN\"}")));
        LoanView firstLoan = policyLoanApi.originateLoan(policyNumber, new BigDecimal("300000"), "TZS", "MPESA-0700000001", "test-agent");
        policyLoanApi.approvePayout(firstLoan.loanId(), "approver"); // money movement step 4: a second person releases the payout
        assertThat(policyLoanApi.getLoan(firstLoan.loanId()).status()).isEqualTo(LoanStatus.DISBURSED);

        BigDecimal preOriginationEncumbrance = encumbranceOf(policyNumber);
        assertThat(preOriginationEncumbrance).as("pre-origination encumbrance must be non-zero for this test to be falsifiable")
            .isEqualByComparingTo("300000");

        // Second loan: the gateway now rejects it.
        wireMock.resetAll();
        wireMock.stubFor(post(urlPathEqualTo("/disburse")).willReturn(okJson(
            "{\"status\":\"REJECTED\",\"reason\":\"INSUFFICIENT_FLOAT\"}")));
        LoanView secondLoan = policyLoanApi.originateLoan(policyNumber, new BigDecimal("200000"), "TZS", "MPESA-0700000002", "test-agent");
        policyLoanApi.approvePayout(secondLoan.loanId(), "approver"); // money movement step 4: a second person releases the payout

        // 3. Reaches DISBURSEMENT_FAILED, with a REVERSAL transaction and the encumbrance
        // genuinely released.
        LoanView reloaded = policyLoanApi.getLoan(secondLoan.loanId());
        assertThat(reloaded.status()).isEqualTo(LoanStatus.DISBURSEMENT_FAILED);

        List<LoanTransaction> transactions = loanTransactionRepository.findByLoanIdOrderByOccurredAt(secondLoan.loanId());
        LoanTransaction reversal = transactions.stream()
            .filter(t -> "REVERSAL".equals(t.getTransactionType()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Expected a REVERSAL loan_transaction row for " + secondLoan.loanId()));
        assertThat(reversal.getAmount()).isEqualByComparingTo("200000");

        // The load-bearing assertion: back to the SAME non-zero value recorded before this
        // second loan was originated -- not merely "some" value, and not zero.
        BigDecimal postFailureEncumbrance = encumbranceOf(policyNumber);
        assertThat(postFailureEncumbrance).isEqualByComparingTo(preOriginationEncumbrance);

        wireMock.verify(exactly(1), postRequestedFor(urlPathEqualTo("/disburse")));
    }
}

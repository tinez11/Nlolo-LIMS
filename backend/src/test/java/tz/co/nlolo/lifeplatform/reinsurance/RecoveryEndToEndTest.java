package tz.co.nlolo.lifeplatform.reinsurance;

import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.DomainEventEnvelope;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.TenantContext;
import tz.co.nlolo.lifeplatform.claims.api.ClaimsApi;
import tz.co.nlolo.lifeplatform.claims.api.ClaimType;
import tz.co.nlolo.lifeplatform.claims.api.DeathClaimDetails;
import tz.co.nlolo.lifeplatform.party.api.PartyApi;
import tz.co.nlolo.lifeplatform.party.api.PartyView;
import tz.co.nlolo.lifeplatform.policy.api.PolicyApi;
import tz.co.nlolo.lifeplatform.product.api.BenefitType;
import tz.co.nlolo.lifeplatform.product.api.FactorType;
import tz.co.nlolo.lifeplatform.product.api.IfrsMeasurementModel;
import tz.co.nlolo.lifeplatform.product.api.ProductApi;
import tz.co.nlolo.lifeplatform.product.api.ProductCategory;
import tz.co.nlolo.lifeplatform.product.api.ProductSnapshotView;
import tz.co.nlolo.lifeplatform.product.api.ProductSummaryView;
import tz.co.nlolo.lifeplatform.reinsurance.api.ReinsuranceApi;
import tz.co.nlolo.lifeplatform.reinsurance.api.TreatyType;
import tz.co.nlolo.lifeplatform.reinsurance.domain.ClaimRecovery;
import tz.co.nlolo.lifeplatform.reinsurance.infrastructure.ClaimRecoveryRepository;
import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.github.tomakehurst.wiremock.client.WireMock.exactly;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static tz.co.nlolo.lifeplatform.ProductFilingFixture.ANY_FILING;
import tz.co.nlolo.lifeplatform.product.api.BenefitCalculationMethod;

/**
 * Task 7, Step 7 -- the real end-to-end proof of claim recovery: {@code ClaimsApi.decideSettlement}
 * (real API, approval branch) -> {@code claims.ClaimSettlementRequested} -> {@code
 * payment.PaymentRequestListener} -> the mobile-money rail (in-process WireMock, {@code
 * ClaimSettlementEndToEndTest}'s exact pattern) -> {@code payment.DisbursementCompleted} -> {@code
 * claims.application.PaymentEventListener} -> the M8-enriched {@code claims.ClaimSettled} -> {@code
 * reinsurance.application.ClaimEventListener} -> {@code RecoveryCalculator} -> a real {@code
 * reinsurance.claim_recovery} row -> {@code reinsurance.RecoveryCalculated} (recorded via the
 * AFTER_COMMIT {@link EventRecorder}, same pattern as {@code CessionEndToEndTest}).
 *
 * <p>Runs against real Postgres as {@code app_role} (NOSUPERUSER NOBYPASSRLS). A claim only reaches
 * SETTLED by going through the real payment request/confirm loop, hence the WireMock rail
 * stand-in copied from {@code ClaimSettlementEndToEndTest}.
 *
 * <p>AFTER_COMMIT chains are synchronous, same thread: by the time {@code decideSettlement} returns,
 * the claim has already gone all the way through payment's confirmation and into reinsurance's
 * recovery calculation. No await/sleep anywhere in this class.
 */
@Testcontainers
@SpringBootTest(classes = Application.class)
@Import(RecoveryEndToEndTest.EventRecorderConfiguration.class)
class RecoveryEndToEndTest {

    private static final String APP_ROLE_PASSWORD = "recovery_e2e_password";
    private static final String CURRENCY = "TZS";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    static WireMockServer wireMock;

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "app_role");
        registry.add("spring.datasource.password", () -> APP_ROLE_PASSWORD);
    }

    @DynamicPropertySource
    static void mobileMoneyProperties(DynamicPropertyRegistry registry) {
        registry.add("mobile-money.base-url", () -> wireMock.baseUrl());
    }

    @BeforeAll
    static void startGatewayAndApplyMigrations() throws Exception {
        wireMock = new WireMockServer(options().dynamicPort());
        wireMock.start();
        MigrationTestSupport.applyMigration(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(),
            "db-migrations/audit/V1__create_audit_schema.sql",
            "db-migrations/audit/V2__rls_fail_closed.sql",
            "db-migrations/audit/V3__q4_2026_partitions.sql",
            "db-migrations/refdata/V1__create_refdata_schema.sql",
            "db-migrations/refdata/V2__seed_policy_loan_parameters.sql",
            "db-migrations/refdata/V3__seed_billing_parameters.sql",
            "db-migrations/refdata/V8__ifrs17_branches_and_channels.sql",
            "db-migrations/refdata/V9__journal_reason_codes.sql",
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
            "db-migrations/reinsurance/V1__create_reinsurance_schema.sql",
            "db-migrations/reinsurance/V2__grants_rls_money_checks_reinsurer_and_projection.sql",
            "db-migrations/reinsurance/V4__projection_product_category.sql",
            "db-migrations/reinsurance/V5__bordereau.sql",
            "db-migrations/reinsurance/V6__scheme_may_open_empty.sql",
            "db-migrations/reinsurance/V7__statement.sql",
            "db-migrations/reinsurance/V8__projection_portfolio.sql", "db-migrations/reinsurance/V9__scheme_premium_may_be_nil.sql", "db-migrations/reinsurance/V10__acted_alone.sql", "db-migrations/reinsurance/V11__settlement.sql", "db-migrations/reinsurance/V12__free_look_reversal.sql", "db-migrations/reinsurance/V13__treaty_needs_approval.sql", "db-migrations/reinsurance/V14__risk_charge.sql",
            "db-migrations/claims/V1__create_claims_schema.sql",
            "db-migrations/claims/V2__grants_rls_money_checks_evidence_and_settlement_columns.sql",
            "db-migrations/claims/V3__registration_idempotency_key.sql",
            "db-migrations/claims/V5__claim_policy_member.sql",
            "db-migrations/claims/V6__exclusion_decline.sql",
            "db-migrations/claims/V7__claim_assessment_assessor_name.sql",
            "db-migrations/claims/V8__claim_evidence_uploaded_by_name.sql",
            "db-migrations/claims/V11__claim_document_request.sql",
            "db-migrations/claims/V12__claim_settled_at.sql",
            "db-migrations/claims/V13__credit_life_statement_evidence.sql",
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
            "db-migrations/payment/V23__balance_withdrawal_purpose.sql",
            "db-migrations/payment/V24__reversed_status.sql",
            "db-migrations/payment/V25__deposit_purpose.sql", "db-migrations/payment/V26__receipt_number.sql", "db-migrations/payment/V27__reinsurance_settlement_purpose.sql");
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("ALTER ROLE app_role LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE PASSWORD '"
                + APP_ROLE_PASSWORD + "'");
        }
    }

    @AfterAll
    static void stopGateway() { wireMock.stop(); }

    /** Records reinsurance.RecoveryCalculated (and claims.ClaimSettled) -- same AFTER_COMMIT pattern as
     * CessionEndToEndTest and CommissionPayoutEndToEndTest. */
    @TestConfiguration
    static class EventRecorderConfiguration {
        @Bean
        EventRecorder recoveryTestEventRecorder() { return new EventRecorder(); }
    }

    static class EventRecorder {
        private final List<DomainEventEnvelope<?>> received = new CopyOnWriteArrayList<>();

        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
        void record(DomainEventEnvelope<?> envelope) { received.add(envelope); }

        void clear() { received.clear(); }

        List<DomainEventEnvelope<?>> ofType(String eventType) {
            return received.stream().filter(e -> eventType.equals(e.eventType())).toList();
        }
    }

    @Autowired private ClaimsApi claimsApi;
    @Autowired private PartyApi partyApi;
    @Autowired private ProductApi productApi;
    @Autowired private PolicyApi policyApi;
    @Autowired private ReinsuranceApi reinsuranceApi;
    @Autowired private ClaimRecoveryRepository claimRecoveryRepository;
    @Autowired private ApplicationEventPublisher eventPublisher;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private EventRecorder eventRecorder;

    private TransactionTemplate transactionTemplate;

    @AfterEach
    void resetAfterEach() {
        TenantContext.clear();
        wireMock.resetAll();
    }

    private TransactionTemplate transactionTemplate() {
        if (transactionTemplate == null) {
            transactionTemplate = new TransactionTemplate(transactionManager);
        }
        return transactionTemplate;
    }

    private record Fixture(UUID applicantId, UUID productId, UUID productVersionId) {}

    /** Mirrors ClaimSettlementEndToEndTest.buildFixture. */
    private Fixture buildFixture(UUID tenantId, String productCode) {
        TenantContext.set(tenantId);
        PartyView applicant = partyApi.registerIndividual("Recovery E2E Applicant " + productCode, LocalDate.of(1985, 3, 1),
            "+25571800" + String.format("%04d", Math.abs(productCode.hashCode() % 10000)), null, "test-agent");
        ProductSummaryView product = productApi.createProduct(productCode, "Recovery E2E Product", ProductCategory.TERM_LIFE, CURRENCY, "actuary");
        productApi.publishVersion(product.productId(), IfrsMeasurementModel.PAA, LocalDate.now(), null,
            List.of(new ProductApi.RatingFactorInput(FactorType.AGE, "30-39", BigDecimal.ONE, 30, 39),
                    new ProductApi.RatingFactorInput(FactorType.SUM_ASSURED_BAND, "LOW", BigDecimal.ONE)),
            List.of(new ProductApi.BenefitInput(BenefitType.DEATH, BenefitCalculationMethod.SUM_ASSURED)),
            null, ANY_FILING, "actuary");
        ProductSnapshotView snapshot = productApi.getActiveSnapshot(product.productId(), LocalDate.now());
        return new Fixture(applicant.partyId(), product.productId(), snapshot.productVersionId());
    }

    /** Sum assured is fixed at 2,000,000 across this class -- every scenario settles the DEATH
     * claim for the FULL sum assured, so recoverable amounts fall out of clean arithmetic. */
    private String issuePolicy(UUID tenantId, Fixture fixture) {
        TenantContext.set(tenantId);
        PolicyApi.IssueRequest request = new PolicyApi.IssueRequest(fixture.applicantId(), fixture.productId(),
            fixture.productVersionId(), new BigDecimal("2000000"), CURRENCY, new BigDecimal("100000.00"), CURRENCY,
            "MONTHLY", null, List.of(), "Recovery E2E test", java.time.LocalDate.now().minusYears(1), null, null, null, null);
        String issuedPolicyNumber = policyApi.issuePolicy(null, request, "test-staff").policyNumber();
        // Cover starts with the first premium. This fixture needs a policy on risk.
        policyApi.activateOnFirstPremium(issuedPolicyNumber);
        return issuedPolicyNumber;
    }

    private void createTreaty(UUID tenantId, TreatyType type, BigDecimal retention, BigDecimal cessionPercent) {
        TenantContext.set(tenantId);
        reinsuranceApi.approveTreaty(reinsuranceApi.createTreaty(new ReinsuranceApi.CreateTreatyRequest(
            "Africa Re", type, retention, CURRENCY, cessionPercent, LocalDate.now().minusMonths(1), null),
            "finance-officer").treatyId(), "treaty-approver");
    }

    /** Registers, assesses (for the full 2,000,000 sum assured), and returns a fresh DEATH claim
     * id, ready to approve -- mirrors ClaimSettlementEndToEndTest's helper of the same shape. */
    private UUID registerAndAssessDeathClaim(UUID tenantId, Fixture fixture, String policyNumber, String regKey, String assessor) {
        TenantContext.set(tenantId);
        ClaimsApi.RegisterClaimRequest request = new ClaimsApi.RegisterClaimRequest(policyNumber, null, fixture.applicantId(),
            ClaimType.DEATH, LocalDate.now().minusDays(1),
            new DeathClaimDetails("Natural causes", "Dar es Salaam", LocalDate.now().minusDays(1), "Dr. Test"));
        UUID claimId = claimsApi.registerClaim(request, regKey, "claims-staff").claimId();
        claimsApi.submitAssessment(claimId, "Consistent with cause of death", new BigDecimal("2000000"), CURRENCY, false, assessor, null);
        return claimId;
    }

    /** Approves settlement for the full 2,000,000 sum assured and drives the real chain (WireMock
     * ACCEPT) all the way through payment's confirmation into claims.ClaimSettled. */
    private void settleClaim(UUID tenantId, UUID claimId, String payeeRef, String settleKey, String approver) {
        TenantContext.set(tenantId);
        claimsApi.decideSettlement(claimId, true, new BigDecimal("2000000"), CURRENCY, null,
            payeeRef, settleKey, approver);
    }

    @Test
    void aQuotaShareCessionRecoversTheCededFractionOfTheSettledAmount() {
        wireMock.stubFor(post(urlPathEqualTo("/disburse")).willReturn(okJson(
            "{\"status\":\"ACCEPTED\",\"gatewayReference\":\"MM-RECOVERY-E2E-QS\"}")));

        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "RECOVERY-E2E-QS");
        // 50% quota share, so the cession -- and the resulting recovery on a full-sum-assured
        // loss -- is exactly half.
        createTreaty(tenantId, TreatyType.QUOTA_SHARE, new BigDecimal("0.00"), new BigDecimal("50.00"));
        String policyNumber = issuePolicy(tenantId, fixture);
        UUID claimId = registerAndAssessDeathClaim(tenantId, fixture, policyNumber, "rec-qs-reg-01", "assessor-qs-01");
        eventRecorder.clear();

        settleClaim(tenantId, claimId, "MPESA-0714000001", "rec-qs-settle-" + claimId, "manager-qs-01");

        TenantContext.set(tenantId);
        List<ClaimRecovery> recoveries = claimRecoveryRepository.findByTenantIdAndClaimId(tenantId, claimId);
        assertThat(recoveries).hasSize(1);
        assertThat(recoveries.get(0).getRecoverableAmount()).isEqualByComparingTo("1000000.00");
        assertThat(recoveries.get(0).getRecoverableCurrency()).isEqualTo(CURRENCY);
        assertThat(eventRecorder.ofType("reinsurance.RecoveryCalculated")).hasSize(1);

        wireMock.verify(exactly(1), postRequestedFor(urlPathEqualTo("/disburse")));
    }

    /**
     * IFRS 17 I3c (user answer Q4, guide B-05 "claim admitted"): the recovery is recorded and published when the claim
     * is APPROVED -- carrying the policy, so finaccounting posts it against the policy's IFRS 17 dimensions -- and does
     * not wait for the money to leave. A rail that refuses the payment leaves the claim unsettled; the reinsurer's
     * share of the incurred claim is an asset all the same.
     */
    @Test
    void theRecoveryIsRecordedAtApprovalWithThePolicyEvenWhenThePaymentFails() {
        wireMock.stubFor(post(urlPathEqualTo("/disburse")).willReturn(okJson(
            "{\"status\":\"REJECTED\",\"gatewayReference\":\"MM-RECOVERY-E2E-APPROVAL\"}")));

        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "RECOVERY-E2E-APPROVAL");
        createTreaty(tenantId, TreatyType.QUOTA_SHARE, new BigDecimal("0.00"), new BigDecimal("50.00"));
        String policyNumber = issuePolicy(tenantId, fixture);
        UUID claimId = registerAndAssessDeathClaim(tenantId, fixture, policyNumber, "rec-approval-reg-01", "assessor-approval-01");
        eventRecorder.clear();

        settleClaim(tenantId, claimId, "MPESA-0714000002", "rec-approval-settle-" + claimId, "manager-approval-01");

        TenantContext.set(tenantId);
        assertThat(claimRecoveryRepository.findByTenantIdAndClaimId(tenantId, claimId)).singleElement()
            .satisfies(r -> assertThat(r.getRecoverableAmount()).isEqualByComparingTo("1000000.00"));
        assertThat(eventRecorder.ofType("reinsurance.RecoveryCalculated")).singleElement().satisfies(e -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> payload = (Map<String, Object>) e.payload();
            assertThat(payload).containsEntry("policyNumber", policyNumber);
        });
        assertThat(eventRecorder.ofType("claims.ClaimSettled")).as("the rail refused: nothing settled").isEmpty();
    }

    /** The investment component is repaid in all circumstances and no reinsurer covers it: only the rest is recovered. */
    @Test
    void onlyTheInsuredPartAboveTheInvestmentComponentIsRecovered() {
        UUID tenantId = UUID.randomUUID();
        createTreaty(tenantId, TreatyType.XOL, new BigDecimal("1500000.00"), null);
        UUID claimId = UUID.randomUUID();
        String policyNumber = "POL-IC-" + claimId.toString().substring(0, 8).toUpperCase();
        publishInTransaction(tenantId, DomainEventEnvelope.of("policy.PolicyActivated", tenantId, Map.of(
            "policyNumber", policyNumber,
            "productId", UUID.randomUUID(),
            "productCategory", "ENDOWMENT",
            "issueDate", LocalDate.now().toString(),
            "sumAssured", Map.of("amount", "5000000.00", "currencyCode", CURRENCY),
            "premium", Map.of("amount", "120000.00", "currencyCode", CURRENCY))));
        eventRecorder.clear();

        publishInTransaction(tenantId, DomainEventEnvelope.of("claims.ClaimApproved", tenantId, Map.of(
            "claimId", claimId,
            "policyNumber", policyNumber,
            "approvedAmount", Map.of("amount", "3000000", "currencyCode", CURRENCY),
            "investmentComponent", "800000.00")));

        TenantContext.set(tenantId);
        // 3,000,000 approved - 800,000 investment component = 2,200,000 insured; less the 1,500,000 retention = 700,000.
        assertThat(claimRecoveryRepository.findByTenantIdAndClaimId(tenantId, claimId)).singleElement()
            .satisfies(r -> assertThat(r.getRecoverableAmount()).isEqualByComparingTo("700000.00"));
    }

    @Test
    void anXolTreatyWithRetentionBelowTheSettledAmountRecoversTheExcessWithNoCession() {
        wireMock.stubFor(post(urlPathEqualTo("/disburse")).willReturn(okJson(
            "{\"status\":\"ACCEPTED\",\"gatewayReference\":\"MM-RECOVERY-E2E-XOL-BELOW\"}")));

        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "RECOVERY-E2E-XOL-BELOW");
        createTreaty(tenantId, TreatyType.XOL, new BigDecimal("1500000.00"), null);
        String policyNumber = issuePolicy(tenantId, fixture);
        UUID claimId = registerAndAssessDeathClaim(tenantId, fixture, policyNumber, "rec-xol-below-reg-01", "assessor-xol-below-01");
        eventRecorder.clear();

        settleClaim(tenantId, claimId, "MPESA-0714000003", "rec-xol-below-settle-" + claimId, "manager-xol-below-01");

        TenantContext.set(tenantId);
        List<ClaimRecovery> recoveries = claimRecoveryRepository.findByTenantIdAndClaimId(tenantId, claimId);
        assertThat(recoveries).hasSize(1);
        // 2,000,000 settled - 1,500,000 retention = 500,000 excess, even though XOL ceded nothing
        // at issuance and therefore has no cession row at all.
        assertThat(recoveries.get(0).getRecoverableAmount()).isEqualByComparingTo("500000.00");
        assertThat(eventRecorder.ofType("reinsurance.RecoveryCalculated")).hasSize(1);
    }

    @Test
    void anXolTreatyWithRetentionAboveTheSettledAmountRecoversNothing() {
        wireMock.stubFor(post(urlPathEqualTo("/disburse")).willReturn(okJson(
            "{\"status\":\"ACCEPTED\",\"gatewayReference\":\"MM-RECOVERY-E2E-XOL-ABOVE\"}")));

        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "RECOVERY-E2E-XOL-ABOVE");
        createTreaty(tenantId, TreatyType.XOL, new BigDecimal("3000000.00"), null);
        String policyNumber = issuePolicy(tenantId, fixture);
        UUID claimId = registerAndAssessDeathClaim(tenantId, fixture, policyNumber, "rec-xol-above-reg-01", "assessor-xol-above-01");
        eventRecorder.clear();

        settleClaim(tenantId, claimId, "MPESA-0714000004", "rec-xol-above-settle-" + claimId, "manager-xol-above-01");

        TenantContext.set(tenantId);
        assertThat(claimRecoveryRepository.findByTenantIdAndClaimId(tenantId, claimId)).isEmpty();
        assertThat(eventRecorder.ofType("reinsurance.RecoveryCalculated")).isEmpty();
    }

    /**
     * A claim settling on a policy reinsurance never learned about (no {@code policy_projection}
     * row) must recover nothing and must not let any exception escape -- the "pre-M8 policy" case
     * {@code ClaimEventListener}'s own log message names. Publishing {@code claims.ClaimSettled}
     * directly (rather than through the real claims/payment chain) is deliberate and sufficient:
     * {@code ClaimEventListener} never queries `claims` or `policy` at all (neither is in this
     * module's {@code allowedDependencies}), so a policy number that never went through {@code
     * PolicyEventListener} is exactly what "no projection row" means, with or without a real Claim
     * row backing it.
     */
    @Test
    void aClaimSettledOnAPolicyWithNoProjectionRowRecoversNothingAndThrowsNoException() {
        UUID tenantId = UUID.randomUUID();
        UUID claimId = UUID.randomUUID();
        String neverIssuedPolicyNumber = "POL-NEVER-ISSUED-" + claimId.toString().substring(0, 8).toUpperCase();
        eventRecorder.clear();

        Map<String, Object> payload = Map.of(
            "claimId", claimId,
            "policyNumber", neverIssuedPolicyNumber,
            "approvedAmount", Map.of("amount", "2000000", "currencyCode", CURRENCY),
            "investmentComponent", "0");
        var envelope = DomainEventEnvelope.of("claims.ClaimApproved", tenantId, payload);
        TenantContext.set(tenantId);
        transactionTemplate().executeWithoutResult(status -> eventPublisher.publishEvent(envelope));

        TenantContext.set(tenantId);
        assertThat(claimRecoveryRepository.findByTenantIdAndClaimId(tenantId, claimId)).isEmpty();
        assertThat(eventRecorder.ofType("reinsurance.RecoveryCalculated")).isEmpty();
    }

    /**
     * A SCHEME IS NEITHER CEDED NOR RECOVERED AGAINST, and the second half of that used not to be
     * true.
     *
     * <p>{@code PolicyEventListener} has always refused to cede a group or credit-life scheme --
     * its sum assured is the total of a member schedule rather than one life, and the treaty model
     * cannot express classes of business or a cession that follows a declining insured amount. But
     * it writes the projection row FIRST and unconditionally, and {@code ClaimEventListener} read
     * "has a projection row" as "was in scope". A scheme always satisfies that, so a settled scheme
     * claim fell through to the XOL path -- which needs no cession at all -- and recovered against
     * a treaty nobody agreed covered it. finaccounting would then have booked the recoverable as a
     * real asset against a real reinsurer.
     *
     * <p><b>Unreachable until the credit-life claim chain existed</b>, which is exactly why it
     * survived review on the cession side: before that, no scheme claim could settle at all.
     *
     * <p>The retention here is deliberately the same 1,500,000 as
     * {@link #anXolTreatyWithRetentionBelowTheSettledAmountRecoversTheExcessWithNoCession}, and the
     * settled amount the same 2,000,000. That test recovers 500,000 on those numbers; this one
     * must recover nothing. The ONLY difference between them is the product category, so a
     * regression that drops the guard cannot hide behind a retention that was never breached.
     */
    @Test
    void aSettledSchemeClaimRecoversNothingEvenUnderAnXolTreatyThatWouldOtherwisePay() {
        UUID tenantId = UUID.randomUUID();
        createTreaty(tenantId, TreatyType.XOL, new BigDecimal("1500000.00"), null);
        UUID claimId = UUID.randomUUID();
        String schemeNumber = "POL-SCHEME-" + claimId.toString().substring(0, 8).toUpperCase();
        eventRecorder.clear();

        // The real producer path, not a hand-seeded row: this is what policy publishes when a
        // credit-life scheme goes on risk, and it is where the category has to survive to.
        publishInTransaction(tenantId, DomainEventEnvelope.of("policy.PolicyActivated", tenantId, Map.of(
            "policyNumber", schemeNumber,
            "productId", UUID.randomUUID(),
            "productCategory", "CREDIT_LIFE",
            "issueDate", LocalDate.now().toString(),
            "sumAssured", Map.of("amount", "240000000.00", "currencyCode", CURRENCY),
            "premium", Map.of("amount", "5200000.00", "currencyCode", CURRENCY))));

        publishInTransaction(tenantId, DomainEventEnvelope.of("claims.ClaimApproved", tenantId, Map.of(
            "claimId", claimId,
            "policyNumber", schemeNumber,
            "approvedAmount", Map.of("amount", "2000000", "currencyCode", CURRENCY),
            "investmentComponent", "0")));

        TenantContext.set(tenantId);
        assertThat(claimRecoveryRepository.findByTenantIdAndClaimId(tenantId, claimId)).isEmpty();
        assertThat(eventRecorder.ofType("reinsurance.RecoveryCalculated")).isEmpty();
    }

    /**
     * The other half of the guard, and the one that makes it falsifiable: an ORDINARY policy on
     * the identical treaty, retention and settled amount still recovers its 500,000. A guard that
     * refused everything would pass the test above and break every real recovery on the platform.
     *
     * <p>Published the same way, so the two differ in exactly one field.
     */
    @Test
    void anOrdinaryPolicyOnTheSameTreatyStillRecoversTheExcess() {
        UUID tenantId = UUID.randomUUID();
        createTreaty(tenantId, TreatyType.XOL, new BigDecimal("1500000.00"), null);
        UUID claimId = UUID.randomUUID();
        String policyNumber = "POL-ORD-" + claimId.toString().substring(0, 8).toUpperCase();
        eventRecorder.clear();

        publishInTransaction(tenantId, DomainEventEnvelope.of("policy.PolicyActivated", tenantId, Map.of(
            "policyNumber", policyNumber,
            "productId", UUID.randomUUID(),
            "productCategory", "INDIVIDUAL_LIFE",
            "issueDate", LocalDate.now().toString(),
            "sumAssured", Map.of("amount", "5000000.00", "currencyCode", CURRENCY),
            "premium", Map.of("amount", "120000.00", "currencyCode", CURRENCY))));

        publishInTransaction(tenantId, DomainEventEnvelope.of("claims.ClaimApproved", tenantId, Map.of(
            "claimId", claimId,
            "policyNumber", policyNumber,
            "approvedAmount", Map.of("amount", "2000000", "currencyCode", CURRENCY),
            "investmentComponent", "0")));

        TenantContext.set(tenantId);
        List<ClaimRecovery> recoveries = claimRecoveryRepository.findByTenantIdAndClaimId(tenantId, claimId);
        assertThat(recoveries).hasSize(1);
        assertThat(recoveries.get(0).getRecoverableAmount()).isEqualByComparingTo("500000.00");
    }

    /**
     * 2026-10-09: a fixed-term deposit's death claim (the balance paid back) recovered half of it from the reinsurer
     * (POL-CD17759E). An investment contract recovers nothing -- here on the XOL path, which needs no cession, on the
     * same treaty and amounts as the ordinary policy above that recovers 500,000.
     */
    @Test
    void anInvestmentContractsClaimRecoversNothingEvenUnderAnXolTreatyThatWouldOtherwisePay() {
        UUID tenantId = UUID.randomUUID();
        createTreaty(tenantId, TreatyType.XOL, new BigDecimal("1500000.00"), null);
        UUID claimId = UUID.randomUUID();
        String policyNumber = "POL-DEP-" + claimId.toString().substring(0, 8).toUpperCase();
        eventRecorder.clear();

        publishInTransaction(tenantId, DomainEventEnvelope.of("policy.PolicyActivated", tenantId, Map.of(
            "policyNumber", policyNumber,
            "productId", UUID.randomUUID(),
            "productCategory", "ENDOWMENT",
            "portfolioCode", "DEP",
            "issueDate", LocalDate.now().toString(),
            "sumAssured", Map.of("amount", "5000000.00", "currencyCode", CURRENCY),
            "premium", Map.of("amount", "5000000.00", "currencyCode", CURRENCY))));

        publishInTransaction(tenantId, DomainEventEnvelope.of("claims.ClaimApproved", tenantId, Map.of(
            "claimId", claimId,
            "policyNumber", policyNumber,
            "approvedAmount", Map.of("amount", "2000000", "currencyCode", CURRENCY),
            "investmentComponent", "0")));

        TenantContext.set(tenantId);
        assertThat(claimRecoveryRepository.findByTenantIdAndClaimId(tenantId, claimId)).isEmpty();
        assertThat(eventRecorder.ofType("reinsurance.RecoveryCalculated")).isEmpty();
    }

    private void publishInTransaction(UUID tenantId, DomainEventEnvelope<?> envelope) {
        TenantContext.set(tenantId);
        transactionTemplate().executeWithoutResult(status -> eventPublisher.publishEvent(envelope));
    }

    /**
     * A real at-least-once redelivery of the M8-enriched {@code claims.ClaimSettled} must still
     * leave exactly one recovery row -- backstopped by {@code ux_recovery_once} and made a
     * no-op earlier by {@code ReinsuranceApiImpl.persistRecovery}'s existence check -- and publish
     * no second {@code RecoveryCalculated}.
     */
    @Test
    void aRedeliveredClaimSettledStillLeavesExactlyOneRecoveryAndPublishesNoSecondEvent() {
        wireMock.stubFor(post(urlPathEqualTo("/disburse")).willReturn(okJson(
            "{\"status\":\"ACCEPTED\",\"gatewayReference\":\"MM-RECOVERY-E2E-REDELIVER\"}")));

        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "RECOVERY-E2E-REDELIVER");
        createTreaty(tenantId, TreatyType.QUOTA_SHARE, new BigDecimal("0.00"), new BigDecimal("50.00"));
        String policyNumber = issuePolicy(tenantId, fixture);
        UUID claimId = registerAndAssessDeathClaim(tenantId, fixture, policyNumber, "rec-redeliver-reg-01", "assessor-redeliver-01");
        eventRecorder.clear();

        settleClaim(tenantId, claimId, "MPESA-0714000005", "rec-redeliver-settle-" + claimId, "manager-redeliver-01");
        TenantContext.set(tenantId);
        assertThat(claimRecoveryRepository.findByTenantIdAndClaimId(tenantId, claimId)).hasSize(1);
        assertThat(eventRecorder.ofType("reinsurance.RecoveryCalculated")).hasSize(1);

        // claims.ClaimSettled, field-for-field from PaymentEventListener's M8-enriched published
        // shape -- only the fields ClaimEventListener actually reads.
        Map<String, Object> payload = Map.of(
            "claimId", claimId,
            "policyNumber", policyNumber,
            "approvedAmount", Map.of("amount", "2000000", "currencyCode", CURRENCY),
            "investmentComponent", "0");
        var envelope = DomainEventEnvelope.of("claims.ClaimApproved", tenantId, payload);
        TenantContext.set(tenantId);
        transactionTemplate().executeWithoutResult(status -> eventPublisher.publishEvent(envelope));

        TenantContext.set(tenantId);
        assertThat(claimRecoveryRepository.findByTenantIdAndClaimId(tenantId, claimId))
            .as("a redelivered ClaimSettled must not double-recover")
            .hasSize(1);
        assertThat(eventRecorder.ofType("reinsurance.RecoveryCalculated"))
            .as("a redelivered ClaimSettled must not publish a second RecoveryCalculated")
            .hasSize(1);
    }
}

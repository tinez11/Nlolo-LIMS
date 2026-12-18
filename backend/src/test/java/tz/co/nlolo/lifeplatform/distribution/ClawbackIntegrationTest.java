package tz.co.nlolo.lifeplatform.distribution;

import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.TenantContext;
import tz.co.nlolo.lifeplatform.distribution.api.AgentView;
import tz.co.nlolo.lifeplatform.distribution.api.CommissionAccrualView;
import tz.co.nlolo.lifeplatform.distribution.api.DistributionApi;
import tz.co.nlolo.lifeplatform.distribution.api.StatementStatus;
import tz.co.nlolo.lifeplatform.distribution.api.TierType;
import tz.co.nlolo.lifeplatform.distribution.domain.CommissionAccrual;
import tz.co.nlolo.lifeplatform.distribution.domain.CommissionStatement;
import tz.co.nlolo.lifeplatform.distribution.domain.PolicyProjectionId;
import tz.co.nlolo.lifeplatform.distribution.infrastructure.CommissionAccrualRepository;
import tz.co.nlolo.lifeplatform.distribution.infrastructure.CommissionStatementRepository;
import tz.co.nlolo.lifeplatform.distribution.infrastructure.PolicyProjectionRepository;
import tz.co.nlolo.lifeplatform.party.api.PartyApi;
import tz.co.nlolo.lifeplatform.party.api.PartyView;
import tz.co.nlolo.lifeplatform.policy.api.PolicyApi;
import tz.co.nlolo.lifeplatform.product.api.BenefitType;
import tz.co.nlolo.lifeplatform.product.api.FactorType;
import tz.co.nlolo.lifeplatform.product.api.IfrsMeasurementModel;
import tz.co.nlolo.lifeplatform.product.api.ProductApi;
import tz.co.nlolo.lifeplatform.product.api.ProductCategory;
import tz.co.nlolo.lifeplatform.product.api.ProductSummaryView;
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
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static tz.co.nlolo.lifeplatform.ProductFilingFixture.ANY_FILING;
import tz.co.nlolo.lifeplatform.product.api.BenefitCalculationMethod;

/**
 * Task 6, Step 4 -- the clawback half of the accrual/clawback pair, exercised through the real
 * chain: {@code policyApi.lapsePolicy} -> the real {@code policy.PolicyLapsed} event -> {@code
 * distribution.application.PolicyEventListener.handlePolicyLapsed}.
 *
 * <p>Runs against real Postgres as {@code app_role} (NOSUPERUSER NOBYPASSRLS), same bootstrap as
 * {@code CommissionAccrualEndToEndTest}. {@code TZ_COMMISSION_CLAWBACK_MONTHS} comes from the real
 * seeded refdata row (V4 -- 12 months, a flagged placeholder per Task 2), not a stub.
 *
 * <p>Two scenarios need a state no published API can drive to (a statement already {@code PAID},
 * and a policy issued long enough ago to be outside the window) -- reached the same way {@code
 * ClaimSettlementEndToEndTest} reaches a {@code PROPOSED} policy: a direct write over a superuser
 * connection (never {@code app_role}), since RLS is irrelevant to a fixture setup step and no
 * production code path can manufacture either state within a single test's runtime.
 */
@Testcontainers
@SpringBootTest(classes = Application.class)
class ClawbackIntegrationTest {

    private static final String APP_ROLE_PASSWORD = "clawback_it_password";
    private static final String CURRENCY = "TZS";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "app_role");
        registry.add("spring.datasource.password", () -> APP_ROLE_PASSWORD);
    }

    @BeforeAll
    static void applyMigrationsAndBootstrapAppRole() throws Exception {
        MigrationTestSupport.applyMigration(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(),
            "db-migrations/audit/V1__create_audit_schema.sql",
            "db-migrations/audit/V2__rls_fail_closed.sql",
            "db-migrations/audit/V3__q4_2026_partitions.sql",
            "db-migrations/refdata/V1__create_refdata_schema.sql",
            "db-migrations/refdata/V2__seed_policy_loan_parameters.sql",
            "db-migrations/refdata/V3__seed_billing_parameters.sql",
            "db-migrations/refdata/V4__seed_distribution_parameters.sql",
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
            // An education-formula product, for its commission (2026-12-18).
            "db-migrations/product/V36__education_terms.sql",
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
            "db-migrations/distribution/V1__create_distribution_schema.sql",
            "db-migrations/distribution/V2__grants_rls_money_checks_projection_and_statement_lifecycle.sql",
            "db-migrations/distribution/V5__agent_channel_and_home_branch.sql",
            "db-migrations/distribution/V6__commission_withholding.sql",
            "db-migrations/distribution/V7__projection_policyholder.sql",
            "db-migrations/distribution/V8__agent_login.sql", "db-migrations/distribution/V9__credit_life_pending_commission.sql", "db-migrations/distribution/V10__scheme_premium_may_be_nil.sql",
            "db-migrations/distribution/V11__commission_payout_approval.sql", "db-migrations/distribution/V12__plan_needs_approval.sql",
            "db-migrations/distribution/V13__login_user_id.sql", "db-migrations/distribution/V14__education_commission.sql");
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("ALTER ROLE app_role LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE PASSWORD '"
                + APP_ROLE_PASSWORD + "'");
        }
    }

    @Autowired private tz.co.nlolo.lifeplatform.distribution.application.PolicyEventListener distributionPolicyEvents;
    @Autowired private tz.co.nlolo.lifeplatform.distribution.application.PremiumEventListener distributionPremiumEvents;

    private List<CommissionAccrual> accrualsOn(UUID tenantId, String policyNumber) {
        return commissionAccrualRepository.findAll().stream()
            .filter(a -> tenantId.equals(a.getTenantId()) && policyNumber.equals(a.getPolicyNumber()))
            .sorted(java.util.Comparator.comparing(CommissionAccrual::getCreatedAt)).toList();
    }

    private void collected(UUID tenantId, String policyNumber, UUID invoiceId, LocalDate due) {
        java.util.Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("invoiceId", invoiceId);
        payload.put("policyNumber", policyNumber);
        payload.put("amount", java.util.Map.of("amount", "78819.27", "currencyCode", CURRENCY));
        payload.put("collectedAt", Instant.now().toString());
        payload.put("dueDate", due.toString());
        payload.put("collection", 1);
        distributionPremiumEvents.onDomainEvent(
            tz.co.nlolo.lifeplatform.DomainEventEnvelope.of("billing.PremiumCollected", tenantId, payload));
    }

    /**
     * The user's 5,000,000 Elimu Cover, sold by an agent (2026-12-18): the agent earns what the premium priced on every
     * payment -- 2,058.47 each in the first 12 months, 560.97 after -- not the product's 10% plan, and nobody above
     * them earns anything. A reversed payment and a lapse take back first-year commission once each (decision 2a).
     */
    @Test
    void anEducationFormulaPlanPaysItsAgentWhatThePremiumPriced() {
        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "EDUFORM");
        String policyNumber = "EDU-" + UUID.randomUUID().toString().substring(0, 8);
        LocalDate commencement = LocalDate.now();

        java.util.Map<String, Object> activated = new java.util.LinkedHashMap<>();
        activated.put("policyNumber", policyNumber);
        activated.put("productId", fixture.productId());
        activated.put("issueDate", commencement.toString());
        activated.put("premium", java.util.Map.of("amount", "78819.27", "currencyCode", CURRENCY));
        activated.put("premiumFrequency", "MONTHLY");
        activated.put("agentOfRecordId", fixture.sellerId());
        activated.put("commencementDate", commencement.toString());
        activated.put("educationCommission", java.util.Map.of("firstYear", "2058.47", "renewal", "560.97"));
        distributionPolicyEvents.onDomainEvent(
            tz.co.nlolo.lifeplatform.DomainEventEnvelope.of("policy.PolicyActivated", tenantId, activated));

        TenantContext.set(tenantId);
        assertThat(accrualsOn(tenantId, policyNumber)).singleElement().satisfies(a -> {
            assertThat(a.getTierType()).isEqualTo(TierType.FIRST_YEAR);
            assertThat(a.getAmount()).as("the formula's amount, not 10% of the premium").isEqualByComparingTo("2058.47");
            assertThat(a.getAgentId()).isEqualTo(fixture.sellerId());
        });

        // The first premium earned at activation; a later one in year one earns the first-year amount, one due on the
        // first anniversary the renewal amount.
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID thirteenth = UUID.randomUUID();
        collected(tenantId, policyNumber, first, commencement);
        collected(tenantId, policyNumber, second, commencement.plusMonths(1));
        collected(tenantId, policyNumber, thirteenth, commencement.plusMonths(12));
        TenantContext.set(tenantId);
        List<CommissionAccrual> earned = accrualsOn(tenantId, policyNumber);
        assertThat(earned).extracting(a -> a.getTierType() + " " + a.getAmount().toPlainString())
            .containsExactlyInAnyOrder("FIRST_YEAR 2058.47", "FIRST_YEAR 2058.47", "RENEWAL 560.97");

        // The second payment is reversed: its first-year commission comes back, in its own tier.
        distributionPremiumEvents.onDomainEvent(tz.co.nlolo.lifeplatform.DomainEventEnvelope.of(
            "billing.PremiumCollectionReversed", tenantId,
            java.util.Map.of("invoiceId", second, "policyNumber", policyNumber, "collection", 1)));
        // A lapse inside the window takes back the rest of the first-year commission -- the reversed one not twice.
        distributionPolicyEvents.onDomainEvent(tz.co.nlolo.lifeplatform.DomainEventEnvelope.of("policy.PolicyLapsed",
            tenantId, java.util.Map.of("policyNumber", policyNumber, "lapsedAt", Instant.now().toString())));

        TenantContext.set(tenantId);
        java.util.Map<TierType, BigDecimal> net = accrualsOn(tenantId, policyNumber).stream().collect(
            java.util.stream.Collectors.groupingBy(CommissionAccrual::getTierType,
                java.util.stream.Collectors.reducing(BigDecimal.ZERO, CommissionAccrual::getAmount, BigDecimal::add)));
        assertThat(net.get(TierType.FIRST_YEAR)).isEqualByComparingTo("0");
        assertThat(net.get(TierType.RENEWAL)).isEqualByComparingTo("560.97");
        assertThat(accrualsOn(tenantId, policyNumber)).hasSize(5);
    }

    /** No commission plan or agent rate can be set on an education-formula product; its own rates are shown instead. */
    @Test
    void anEducationFormulaProductTakesNoCommissionPlan() {
        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "EDUPLAN");
        TenantContext.set(tenantId);
        UUID[] product = tz.co.nlolo.lifeplatform.underwriting.EducationTestFixtures.publish(productApi,
            tz.co.nlolo.lifeplatform.product.api.EducationBasis.bumacoSample());

        assertThat(distributionApi.formulaCommission(product[0])).hasValueSatisfying(r -> {
            assertThat(r.savingsFirstYearPercent()).isEqualByComparingTo("2");
            assertThat(r.savingsRenewalPercent()).isEqualByComparingTo("0.5");
            assertThat(r.protectionFirstYearPercent()).isEqualByComparingTo("15");
            assertThat(r.protectionRenewalPercent()).isEqualByComparingTo("5");
        });
        assertThat(distributionApi.formulaCommission(fixture.productId())).isEmpty();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> distributionApi.createCommissionPlan(product[0],
                List.of(new DistributionApi.CommissionRuleInput(TierType.FIRST_YEAR, new BigDecimal("0.10"), null, null)),
                "actuary"))
            .isInstanceOf(tz.co.nlolo.lifeplatform.distribution.api.DistributionValidationException.class)
            .hasMessageContaining("education formula");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> distributionApi.setAgentCommissionRate(
                fixture.sellerId(), product[0], new BigDecimal("12.5"), "actuary"))
            .isInstanceOf(tz.co.nlolo.lifeplatform.distribution.api.DistributionValidationException.class);
    }

    @Autowired private DistributionApi distributionApi;
    @Autowired private PartyApi partyApi;
    @Autowired private ProductApi productApi;
    @Autowired private PolicyApi policyApi;
    @Autowired private PolicyProjectionRepository policyProjectionRepository;
    @Autowired private CommissionAccrualRepository commissionAccrualRepository;
    @Autowired private CommissionStatementRepository commissionStatementRepository;

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private record Fixture(UUID sellerId, UUID productId, UUID productVersionId) {}

    private Fixture buildFixture(UUID tenantId, String tag) {
        TenantContext.set(tenantId);
        ProductSummaryView product = productApi.createProduct("DIST-CLAW-" + tag, "Clawback IT Product " + tag,
            ProductCategory.TERM_LIFE, CURRENCY, "actuary");
        productApi.publishVersion(product.productId(), IfrsMeasurementModel.PAA, LocalDate.now(), null,
            List.of(new ProductApi.RatingFactorInput(FactorType.AGE, "30-39", BigDecimal.ONE, 30, 39),
                    new ProductApi.RatingFactorInput(FactorType.SUM_ASSURED_BAND, "LOW", BigDecimal.ONE)),
            List.of(new ProductApi.BenefitInput(BenefitType.DEATH, BenefitCalculationMethod.SUM_ASSURED)),
            null, ANY_FILING, "actuary");
        UUID productVersionId = productApi.getActiveSnapshot(product.productId(), LocalDate.now()).productVersionId();

        distributionApi.approveCommissionPlan(distributionApi.createCommissionPlan(product.productId(), List.of(
            new DistributionApi.CommissionRuleInput(TierType.FIRST_YEAR, new BigDecimal("0.10"), null, null)),
            "actuary").commissionPlanId(), "plan-approver");

        PartyView agentParty = partyApi.registerIndividual("Clawback IT Agent " + tag, LocalDate.of(1985, 1, 1),
            "+25571" + String.format("%07d", Math.abs(tag.hashCode() % 10000000)), null, "test-agent");
        partyApi.submitKycEvidence(agentParty.partyId(), tz.co.nlolo.lifeplatform.party.api.KycStatus.VERIFIED,
            "doc-ref-" + tag, "kyc-officer");
        AgentView agent = distributionApi.onboardAgent(new DistributionApi.OnboardAgentRequest(
            agentParty.partyId(), "LIC-CLAW-" + tag, LocalDate.now().plusYears(1), null), "staff-1");

        return new Fixture(agent.agentId(), product.productId(), productVersionId);
    }

    private String issuePolicy(UUID tenantId, Fixture fixture, BigDecimal premium, String tag) {
        TenantContext.set(tenantId);
        PartyView policyholder = partyApi.registerIndividual("Clawback IT Policyholder " + tag,
            LocalDate.of(1980, 6, 1), "+25572" + String.format("%07d", Math.abs(tag.hashCode() % 10000000)), null, "test-agent");
        PolicyApi.IssueRequest request = new PolicyApi.IssueRequest(policyholder.partyId(), fixture.productId(),
            fixture.productVersionId(), new BigDecimal("2000000"), CURRENCY, premium, CURRENCY, "MONTHLY",
            fixture.sellerId(), List.of(), "Clawback IT test");
        String issuedPolicyNumber = policyApi.issuePolicy(null, request, "test-staff").policyNumber();
        // Cover starts with the first premium. This fixture needs a policy on risk.
        policyApi.activateOnFirstPremium(issuedPolicyNumber);
        return issuedPolicyNumber;
    }

    private CommissionAccrual originalFirstYearAccrual(UUID tenantId, String policyNumber) {
        List<CommissionAccrual> accruals = commissionAccrualRepository
            .findByTenantIdAndPolicyNumberAndTierTypeAndReversesAccrualIdIsNull(tenantId, policyNumber, TierType.FIRST_YEAR);
        assertThat(accruals).as("expected a real FIRST_YEAR accrual from the real issuance chain").hasSize(1);
        return accruals.get(0);
    }

    private List<CommissionAccrual> reversalsOf(UUID tenantId, UUID originalAccrualId) {
        return commissionAccrualRepository.findAll().stream()
            .filter(a -> tenantId.equals(a.getTenantId()) && originalAccrualId.equals(a.getReversesAccrualId()))
            .toList();
    }

    /** Backdates {@code distribution.commission_statement}'s period and marks it PAID, over a
     * superuser connection -- no published API can reach PAID (Task 6's own scope stops at
     * accrual/clawback), and backdating the period is what keeps this statement genuinely
     * DIFFERENT from "today's" open statement the clawback will target, exactly as a real PAID
     * statement from a prior, already-closed-and-paid period would be. */
    private void backdateAndMarkStatementPaid(UUID statementId, String period) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             PreparedStatement update = connection.prepareStatement(
                 "UPDATE distribution.commission_statement SET period = ?, status = 'PAID', paid_at = now() "
                     + "WHERE statement_id = ?")) {
            update.setString(1, period);
            update.setObject(2, statementId);
            update.executeUpdate();
        }
    }

    /** Backdates {@code distribution.policy_projection.issue_date}, over a superuser connection,
     * to simulate a policy old enough to have fallen outside the clawback window -- something no
     * published API can do (issue dates are always "today" per {@code PolicyApiImpl.issuePolicy}). */
    private void backdateProjectionIssueDate(UUID tenantId, String policyNumber, LocalDate issueDate) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             PreparedStatement update = connection.prepareStatement(
                 "UPDATE distribution.policy_projection SET issue_date = ? WHERE tenant_id = ? AND policy_number = ?")) {
            update.setObject(1, issueDate);
            update.setObject(2, tenantId);
            update.setString(3, policyNumber);
            update.executeUpdate();
        }
    }

    /**
     * Finance finding 187 / D8 (2026-11-12): a commission booked at the wrong amount is reversed in full and restated,
     * the original row untouched, the statement's total the corrected figure -- and a second correction is refused.
     */
    @Test
    void aWrongCommissionIsReversedAndRestatedOnce() {
        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "CORRECT");
        String policyNumber = issuePolicy(tenantId, fixture, new BigDecimal("100000.00"), "CORRECT-01");

        TenantContext.set(tenantId);
        CommissionAccrual original = originalFirstYearAccrual(tenantId, policyNumber);
        assertThat(original.getAmount()).isEqualByComparingTo("10000.00");

        List<tz.co.nlolo.lifeplatform.distribution.api.CommissionAccrualView> booked =
            distributionApi.correctAccrual(original.getAccrualId(), new BigDecimal("5000.00"), "rate typed as 10%, agreed 5%",
                "finance-1");

        assertThat(booked).extracting(a -> a.amount().setScale(2).toPlainString()).containsExactly("-10000.00", "5000.00");
        assertThat(commissionAccrualRepository.findById(original.getAccrualId()).orElseThrow().getAmount())
            .isEqualByComparingTo("10000.00");
        CommissionStatement statement = commissionStatementRepository
            .findByStatementIdAndTenantId(original.getStatementId(), tenantId).orElseThrow();
        assertThat(statement.getTotalAmount()).isEqualByComparingTo("5000.00");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> distributionApi.correctAccrual(original.getAccrualId(),
                new BigDecimal("4000.00"), "again", "finance-1"))
            .hasMessageContaining("already been corrected");
    }

    /** Finance finding 187: a rate above 100% of the premium is refused at the plan. */
    @Test
    void aCommissionRateAboveTheWholePremiumIsRefused() {
        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "CAP");
        TenantContext.set(tenantId);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> distributionApi.createCommissionPlan(fixture.productId(),
                List.of(new DistributionApi.CommissionRuleInput(TierType.FIRST_YEAR, new BigDecimal("5.0000"), null, null)),
                "finance-1"))
            .hasMessageContaining("cannot be more than 100%");
    }

    @Test
    void aLapseInsideTheWindowReversesTheFirstYearAccrualLeavingTheOriginalRowIntact() {
        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "INSIDE");
        String policyNumber = issuePolicy(tenantId, fixture, new BigDecimal("100000.00"), "INSIDE-01");

        TenantContext.set(tenantId);
        CommissionAccrual original = originalFirstYearAccrual(tenantId, policyNumber);
        assertThat(original.getAmount()).isEqualByComparingTo("10000.00");

        // Lapsed "now" -- 0 months after an issue date of "today", well inside the 12-month
        // default window (TZ_COMMISSION_CLAWBACK_MONTHS, V4's real seeded value).
        policyApi.lapsePolicy(policyNumber, "test-staff");

        TenantContext.set(tenantId);
        // The original row is untouched -- append-only, never mutated.
        CommissionAccrual originalAfter = commissionAccrualRepository.findById(original.getAccrualId()).orElseThrow();
        assertThat(originalAfter.getAmount()).isEqualByComparingTo("10000.00");
        assertThat(originalAfter.getReversesAccrualId()).isNull();

        // A reversal exists, negated, pointing back at the original.
        List<CommissionAccrual> reversals = reversalsOf(tenantId, original.getAccrualId());
        assertThat(reversals).hasSize(1);
        CommissionAccrual reversal = reversals.get(0);
        assertThat(reversal.getAmount()).isEqualByComparingTo("-10000.00");
        assertThat(reversal.getAgentId()).isEqualTo(fixture.sellerId());
        assertThat(reversal.getSourceRef()).isEqualTo(original.getAccrualId().toString());

        // Same calendar period as the (same-day) issuance, so the reversal lands in the SAME
        // statement as the original -- net total zero, read back from the database.
        assertThat(reversal.getStatementId()).isEqualTo(original.getStatementId());
        CommissionStatement statement = commissionStatementRepository
            .findByStatementIdAndTenantId(original.getStatementId(), tenantId).orElseThrow();
        assertThat(statement.getTotalAmount()).isEqualByComparingTo("0.00");
    }

    @Test
    void aLapseOutsideTheWindowChangesNothing() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "OUTSIDE");
        String policyNumber = issuePolicy(tenantId, fixture, new BigDecimal("100000.00"), "OUTSIDE-01");

        TenantContext.set(tenantId);
        CommissionAccrual original = originalFirstYearAccrual(tenantId, policyNumber);
        CommissionStatement statementBefore = commissionStatementRepository
            .findByStatementIdAndTenantId(original.getStatementId(), tenantId).orElseThrow();
        BigDecimal totalBefore = statementBefore.getTotalAmount();

        // 20 months before "now" -- well beyond the 12-month default window.
        backdateProjectionIssueDate(tenantId, policyNumber, LocalDate.now().minusMonths(20));

        policyApi.lapsePolicy(policyNumber, "test-staff");

        TenantContext.set(tenantId);
        // No reversal was created.
        assertThat(reversalsOf(tenantId, original.getAccrualId())).isEmpty();
        assertThat(commissionAccrualRepository
            .findByTenantIdAndPolicyNumberAndTierTypeAndReversesAccrualIdIsNull(tenantId, policyNumber, TierType.FIRST_YEAR))
            .hasSize(1);
        CommissionStatement statementAfter = commissionStatementRepository
            .findByStatementIdAndTenantId(original.getStatementId(), tenantId).orElseThrow();
        assertThat(statementAfter.getTotalAmount()).isEqualByComparingTo(totalBefore);
    }

    @Test
    void aLapseAgainstAnAlreadyPaidStatementBooksTheReversalInTheOpenPeriodAndLeavesThePaidTotalUntouched() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "PAID");
        String policyNumber = issuePolicy(tenantId, fixture, new BigDecimal("100000.00"), "PAID-01");

        TenantContext.set(tenantId);
        CommissionAccrual original = originalFirstYearAccrual(tenantId, policyNumber);
        UUID originalStatementId = original.getStatementId();

        // Backdate the original's own statement to a prior, already-closed-and-paid period --
        // otherwise it WOULD be "today's" open statement, and the reversal (correctly) landing
        // there would not exercise the "never alter a PAID statement" guarantee this test exists
        // to prove.
        String priorPeriod = YearMonth.now().minusMonths(3).toString();
        backdateAndMarkStatementPaid(originalStatementId, priorPeriod);

        TenantContext.set(tenantId);
        CommissionStatement paidStatementBefore = commissionStatementRepository
            .findByStatementIdAndTenantId(originalStatementId, tenantId).orElseThrow();
        assertThat(paidStatementBefore.getStatus()).isEqualTo(StatementStatus.PAID);
        BigDecimal paidTotalBefore = paidStatementBefore.getTotalAmount();
        long versionBefore = paidStatementBefore.getVersion();

        policyApi.lapsePolicy(policyNumber, "test-staff");

        TenantContext.set(tenantId);
        // The reversal exists and booked into a DIFFERENT statement -- today's fresh OPEN one.
        List<CommissionAccrual> reversals = reversalsOf(tenantId, original.getAccrualId());
        assertThat(reversals).hasSize(1);
        CommissionAccrual reversal = reversals.get(0);
        assertThat(reversal.getStatementId()).isNotEqualTo(originalStatementId);
        CommissionStatement openStatement = commissionStatementRepository
            .findByStatementIdAndTenantId(reversal.getStatementId(), tenantId).orElseThrow();
        assertThat(openStatement.getStatus()).isEqualTo(StatementStatus.OPEN);
        assertThat(openStatement.getPeriod()).isEqualTo(YearMonth.now().toString());
        assertThat(openStatement.getTotalAmount()).isEqualByComparingTo("-10000.00");

        // The PAID statement is completely untouched: same total, same version.
        CommissionStatement paidStatementAfter = commissionStatementRepository
            .findByStatementIdAndTenantId(originalStatementId, tenantId).orElseThrow();
        assertThat(paidStatementAfter.getTotalAmount()).isEqualByComparingTo(paidTotalBefore);
        assertThat(paidStatementAfter.getStatus()).isEqualTo(StatementStatus.PAID);
        assertThat(paidStatementAfter.getVersion()).isEqualTo(versionBefore);
    }

    @Test
    void aFreeLookCancellationClawsBackWithNoWindowAtAll() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "FREELOOK");
        String policyNumber = issuePolicy(tenantId, fixture, new BigDecimal("100000.00"), "FREELOOK-01");

        TenantContext.set(tenantId);
        CommissionAccrual original = originalFirstYearAccrual(tenantId, policyNumber);
        assertThat(original.getAmount()).isEqualByComparingTo("10000.00");

        // 20 months before "now" -- the date at which a LAPSE claws back nothing, because cover
        // genuinely ran for those months and the agent earned something for writing it.
        backdateProjectionIssueDate(tenantId, policyNumber, LocalDate.now().minusMonths(20));

        policyApi.cancelForFreeLook(policyNumber, "fin-2");

        TenantContext.set(tenantId);
        // Free-look undoes the sale FROM INCEPTION, so the window does not apply and the whole
        // accrual goes back. This is the one assertion that distinguishes the two handlers: run it
        // through handlePolicyLapsed instead and it finds no reversal at all.
        List<CommissionAccrual> reversals = reversalsOf(tenantId, original.getAccrualId());
        assertThat(reversals).hasSize(1);
        assertThat(reversals.get(0).getAmount()).isEqualByComparingTo("-10000.00");
        assertThat(reversals.get(0).getAgentId()).isEqualTo(fixture.sellerId());
        assertThat(reversals.get(0).getSourceRef()).isEqualTo(original.getAccrualId().toString());
        // Append-only: the original row is never rewritten.
        assertThat(commissionAccrualRepository.findById(original.getAccrualId()).orElseThrow().getAmount())
            .isEqualByComparingTo("10000.00");
    }

    @Test
    void aLapseForAPolicyWithNoProjectionRowIsASilentNoOp() {
        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "NOPROJ");
        String policyNumber = issuePolicy(tenantId, fixture, new BigDecimal("100000.00"), "NOPROJ-01");

        TenantContext.set(tenantId);
        CommissionAccrual original = originalFirstYearAccrual(tenantId, policyNumber);

        // Simulates a pre-M7 policy: the projection row this listener itself created is removed,
        // the same "reach an otherwise unreachable state directly via the repository" idiom
        // DistributionApiIntegrationTest already uses.
        policyProjectionRepository.deleteById(new PolicyProjectionId(tenantId, policyNumber));

        // Must not throw, and must not touch the accrual/statement at all.
        policyApi.lapsePolicy(policyNumber, "test-staff");

        TenantContext.set(tenantId);
        assertThat(reversalsOf(tenantId, original.getAccrualId())).isEmpty();
        assertThat(commissionAccrualRepository
            .findByTenantIdAndPolicyNumberAndTierTypeAndReversesAccrualIdIsNull(tenantId, policyNumber, TierType.FIRST_YEAR))
            .hasSize(1);

        // With no projection row there is no client or product to name -- nulls, not an error. The date still stands.
        assertThat(distributionApi.listAccrualsForPolicy(policyNumber)).singleElement().satisfies(line -> {
            assertThat(line.clientPartyId()).isNull();
            assertThat(line.clientName()).isNull();
            assertThat(line.productId()).isNull();
            assertThat(line.productName()).isNull();
            assertThat(line.accruedOn()).isNotNull();
        });
    }

    /** Agent commission view: a clawback line names the same client and product as the line it reverses, carries a
     * negative amount, and is dated -- read through the API the screen uses, not the repository. */
    @Test
    void aClawbackLineCarriesTheClientProductAndDateOfTheLineItReverses() {
        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "ENRICH");
        String policyNumber = issuePolicy(tenantId, fixture, new BigDecimal("100000.00"), "ENRICH-01");
        policyApi.lapsePolicy(policyNumber, "test-staff");

        TenantContext.set(tenantId);
        UUID statementId = originalFirstYearAccrual(tenantId, policyNumber).getStatementId();
        List<CommissionAccrualView> lines = distributionApi.listAccruals(statementId);

        assertThat(lines).hasSize(2);
        assertThat(lines).allSatisfy(line -> {
            assertThat(line.clientName()).isEqualTo("Clawback IT Policyholder ENRICH-01");
            assertThat(line.productName()).isEqualTo("Clawback IT Product ENRICH");
            assertThat(line.productId()).isEqualTo(fixture.productId());
            assertThat(line.accruedOn()).isEqualTo(LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam")));
        });
        assertThat(lines).filteredOn(line -> line.reversesAccrualId() != null).singleElement()
            .satisfies(clawback -> assertThat(clawback.amount()).isEqualByComparingTo("-10000.00"));
    }

    /** Agent commission view (V7): the projection keeps who holds the policy, from PolicyActivated, and V7 backfills
     * a row written before the column existed -- re-applied here against a row whose holder has been cleared, which
     * is exactly the state every pre-V7 row is in. */
    @Test
    void theProjectionRecordsThePolicyholderAndV7BackfillsARowThatLacksIt() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Fixture fixture = buildFixture(tenantId, "HOLDER");
        String policyNumber = issuePolicy(tenantId, fixture, new BigDecimal("100000.00"), "HOLDER-01");

        TenantContext.set(tenantId);
        UUID holder = policyApi.getPolicy(policyNumber).policyholderPartyId();
        assertThat(policyProjectionRepository.findByTenantIdAndPolicyNumber(tenantId, policyNumber).orElseThrow()
            .getPolicyholderPartyId()).isEqualTo(holder);

        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             PreparedStatement clear = connection.prepareStatement(
                 "UPDATE distribution.policy_projection SET policyholder_party_id = NULL "
                     + "WHERE tenant_id = ? AND policy_number = ?")) {
            clear.setObject(1, tenantId);
            clear.setString(2, policyNumber);
            assertThat(clear.executeUpdate()).isEqualTo(1);
        }

        MigrationTestSupport.applyMigration(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(),
            "db-migrations/distribution/V7__projection_policyholder.sql",
            "db-migrations/distribution/V8__agent_login.sql", "db-migrations/distribution/V9__credit_life_pending_commission.sql", "db-migrations/distribution/V10__scheme_premium_may_be_nil.sql",
            "db-migrations/distribution/V11__commission_payout_approval.sql", "db-migrations/distribution/V12__plan_needs_approval.sql",
            "db-migrations/distribution/V13__login_user_id.sql", "db-migrations/distribution/V14__education_commission.sql");

        assertThat(policyProjectionRepository.findByTenantIdAndPolicyNumber(tenantId, policyNumber).orElseThrow()
            .getPolicyholderPartyId()).isEqualTo(holder);
    }
}

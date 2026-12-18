package tz.co.nlolo.lifeplatform.distribution;

import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.SpecTypeConformance;
import tz.co.nlolo.lifeplatform.TenantContext;
import tz.co.nlolo.lifeplatform.distribution.api.DistributionApi;
import tz.co.nlolo.lifeplatform.distribution.api.StatementStatus;
import tz.co.nlolo.lifeplatform.distribution.api.TierType;
import tz.co.nlolo.lifeplatform.distribution.domain.CommissionStatement;
import tz.co.nlolo.lifeplatform.distribution.infrastructure.CommissionStatementRepository;
import tz.co.nlolo.lifeplatform.party.api.KycStatus;
import tz.co.nlolo.lifeplatform.party.api.PartyApi;
import tz.co.nlolo.lifeplatform.party.api.PartyView;
import tz.co.nlolo.lifeplatform.policy.api.PolicyApi;
import tz.co.nlolo.lifeplatform.product.api.BenefitType;
import tz.co.nlolo.lifeplatform.product.api.FactorType;
import tz.co.nlolo.lifeplatform.product.api.IfrsMeasurementModel;
import tz.co.nlolo.lifeplatform.product.api.ProductApi;
import tz.co.nlolo.lifeplatform.product.api.ProductCategory;
import tz.co.nlolo.lifeplatform.product.api.ProductSummaryView;
import com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

// Deliberately NOT a wildcard import: WireMock.post(String) and MockMvcRequestBuilders.post(String)
// collide, and this class needs both. WireMock's stub builder stays qualified as WireMock.post(...).
import static com.github.tomakehurst.wiremock.client.WireMock.exactly;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static tz.co.nlolo.lifeplatform.ProductFilingFixture.ANY_FILING;
import tz.co.nlolo.lifeplatform.product.api.BenefitCalculationMethod;

/**
 * Task 10: HTTP-level contract coverage for {@code AgentController}/{@code CommissionPlanController}
 * against {@code api/openapi/openapi-distribution.yaml}. Follows {@code ClaimsContractTest}'s
 * structure: {@code @Testcontainers} + {@code @AutoConfigureMockMvc} + {@code @SpringBootTest} +
 * {@code jwt()} post-processors + {@code openApi().isValid(SPEC_PATH)} <b>paired with</b>
 * {@link SpecTypeConformance#matchesDeclaredTypes} on every response carrying a decimal --
 * {@code isValid} provably does NOT enforce primitive JSON types, which is how a
 * {@code type: string} field emitted as a bare number slipped through in M6.
 *
 * <p>Fixtures are seeded through the module APIs directly; only the operation actually under test
 * goes through HTTP. <b>Every 403 test seeds a real, valid target first</b>, so a broken
 * {@code @PreAuthorize} or ownership check surfaces as 200/201/202 rather than an incidental 404
 * that would pass for the wrong reason.
 *
 * <p>WireMock and payment's migrations are present only because the payout endpoint's 202 path
 * genuinely publishes {@code distribution.CommissionPayoutRequested}, which {@code payment}'s
 * AFTER_COMMIT listener consumes synchronously on the same thread and drives to the rail. Without
 * them the endpoint would still answer 202 (that listener swallows and logs its own failures), so
 * the test would pass while the chain behind it was broken -- exactly the kind of hollow green
 * this suite has been bitten by before.
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(classes = Application.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class DistributionContractTest {

    private static final String SPEC_PATH = "api/openapi/openapi-distribution.yaml";
    private static final String CURRENCY = "TZS";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    static WireMockServer wireMock;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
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
            "db-migrations/refdata/V4__seed_distribution_parameters.sql",
            "db-migrations/refdata/V8__ifrs17_branches_and_channels.sql",
            // This class validates a branch against the live set, so it needs the network as it stands:
            // V10 adds Moshi and Tanga, V11 retires Mwanza, Dodoma and Zanzibar out of it.
            "db-migrations/refdata/V10__add_moshi_and_tanga_branches.sql",
            "db-migrations/refdata/V11__retire_mwanza_dodoma_zanzibar_branches.sql",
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
            "db-migrations/distribution/V1__create_distribution_schema.sql",
            "db-migrations/distribution/V2__grants_rls_money_checks_projection_and_statement_lifecycle.sql",
            "db-migrations/distribution/V5__agent_channel_and_home_branch.sql",
            "db-migrations/distribution/V6__commission_withholding.sql",
            "db-migrations/distribution/V7__projection_policyholder.sql",
            "db-migrations/distribution/V8__agent_login.sql", "db-migrations/distribution/V9__credit_life_pending_commission.sql", "db-migrations/distribution/V10__scheme_premium_may_be_nil.sql",
            "db-migrations/distribution/V11__commission_payout_approval.sql", "db-migrations/distribution/V12__plan_needs_approval.sql",
            "db-migrations/distribution/V13__login_user_id.sql", "db-migrations/distribution/V14__education_commission.sql",
            // IFRS 17 I3b: a payout reads the commission withholding rate from the accounting policy register.
            "db-migrations/finaccounting/V1__create_finaccounting_schema.sql",
            "db-migrations/finaccounting/V2__grants_rls_chart_of_accounts_journal_entry_and_posting_columns.sql",
            "db-migrations/finaccounting/V3__account_code_foreign_key.sql",
            "db-migrations/finaccounting/V4__chart_of_account_writable_via_api.sql",
            "db-migrations/finaccounting/V5__chart_of_account_hierarchy.sql",
            "db-migrations/finaccounting/V7__q4_2026_partitions.sql",
            "db-migrations/finaccounting/V10__ifrs17_ledger_foundation.sql",
            "db-migrations/finaccounting/V11__groups_and_policy_classification.sql",
            "db-migrations/finaccounting/V12__unposted_events_and_paa_earning.sql",
            "db-migrations/finaccounting/V13__disbursement_method.sql",
            "db-migrations/finaccounting/V14__manual_journals.sql",
            "db-migrations/finaccounting/V15__engine_period_cycle.sql",
            "db-migrations/finaccounting/V16__expense_allocation.sql",
            "db-migrations/finaccounting/V17__year_end_close.sql",
            "db-migrations/finaccounting/V18__policy_snapshot_lives.sql", "db-migrations/finaccounting/V19__acted_alone.sql", "db-migrations/finaccounting/V20__dismissal_needs_a_second_person.sql", "db-migrations/finaccounting/V21__baseline_sign_off.sql", "db-migrations/finaccounting/V22__share_register.sql",
            "db-migrations/payment/V1__create_payment_schema.sql",
            "db-migrations/payment/V16__payment_policy_number.sql",
            "db-migrations/payment/V2__grants_rls_money_checks_version_and_tenant_scoped_registries.sql",
            "db-migrations/payment/V3__inbound_callback_tenant_resolver.sql",
            "db-migrations/payment/V4__in_doubt_status_and_id_based_callback_resolvers.sql",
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
        // An agent login with no email texts its first password through communication (2026-10-28).
        MigrationTestSupport.applyMigration(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(),
            tz.co.nlolo.lifeplatform.accumulation.DepositTestMigrations.COMMUNICATION);
    }

    @AfterAll
    static void stopGateway() { wireMock.stop(); }

    @Autowired private MockMvc mockMvc;
    @Autowired private PartyApi partyApi;
    @Autowired private ProductApi productApi;
    @Autowired private PolicyApi policyApi;
    @Autowired private DistributionApi distributionApi;
    @Autowired private CommissionStatementRepository commissionStatementRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    /** Keycloak's agents realm, as the platform drives it: what is under test is what it is asked to do. */
    @org.springframework.boot.test.mock.mockito.MockBean private tz.co.nlolo.lifeplatform.distribution.application.AgentLogins agentLogins;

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

    // --- token shapes -------------------------------------------------------------------------

    /** FINANCE_OFFICER is the role AgentController's javadoc records as the decision for
     * "onboard, administer" -- there is no AGENCY_MANAGER role in the staff realm. */
    private static RequestPostProcessor financeStaffOf(UUID tenantId) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_STAFF"),
                                 new SimpleGrantedAuthority("ROLE_FINANCE_OFFICER"))
            .jwt(builder -> builder.subject("finance-officer").claim("tenant_id", tenantId.toString()));
    }

    /** A second finance officer: the second person on a plan approval. */
    private static RequestPostProcessor secondFinanceStaffOf(UUID tenantId) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_STAFF"),
                                 new SimpleGrantedAuthority("ROLE_FINANCE_OFFICER"))
            .jwt(builder -> builder.subject("finance-officer-2").claim("tenant_id", tenantId.toString()));
    }

    /** Staff, but the WRONG fine-grained role -- proves the gate is on FINANCE_OFFICER/ADMIN and
     * not merely on being staff. */
    private static RequestPostProcessor underwriterStaffOf(UUID tenantId) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_STAFF"),
                                 new SimpleGrantedAuthority("ROLE_UNDERWRITER"))
            .jwt(builder -> builder.subject("underwriter").claim("tenant_id", tenantId.toString()));
    }

    private static RequestPostProcessor agentOf(UUID tenantId, UUID partyId) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_AGENTS"))
            .jwt(builder -> builder.subject("agent").claim("tenant_id", tenantId.toString())
                .claim("party_id", partyId.toString()));
    }

    // --- fixtures -----------------------------------------------------------------------------

    private UUID createActiveProduct(UUID tenantId, String code) {
        TenantContext.set(tenantId);
        ProductSummaryView product = productApi.createProduct(code, "Distribution Contract Product " + code,
            ProductCategory.TERM_LIFE, CURRENCY, "actuary");
        productApi.publishVersion(product.productId(), IfrsMeasurementModel.PAA, LocalDate.now(), null,
            List.of(new ProductApi.RatingFactorInput(FactorType.AGE, "30-39", BigDecimal.ONE, 30, 39),
                    new ProductApi.RatingFactorInput(FactorType.SUM_ASSURED_BAND, "LOW", BigDecimal.ONE)),
            List.of(new ProductApi.BenefitInput(BenefitType.DEATH, BenefitCalculationMethod.SUM_ASSURED)),
            null, ANY_FILING, "actuary");
        TenantContext.clear();
        return product.productId();
    }

    private PartyView verifiedParty(UUID tenantId, String tag) {
        TenantContext.set(tenantId);
        PartyView party = partyApi.registerIndividual("Distribution Contract " + tag, LocalDate.of(1985, 1, 1),
            "+25576" + String.format("%07d", Math.abs((tag + tenantId).hashCode() % 10000000)), null, "test-agent");
        partyApi.submitKycEvidence(party.partyId(), KycStatus.VERIFIED, "doc-" + tag, "kyc-officer");
        TenantContext.clear();
        return party;
    }

    private record Agent(UUID agentId, UUID partyId) {}

    /** Licence numbers must stay within {@code agent_profile.license_number}'s VARCHAR(50): a
     * full UUID suffix plus a descriptive tag overruns it, and the resulting integrity violation
     * used to be reported as a duplicate licence (fixed in DistributionApiImpl, pinned by
     * {@link #onboardAgentReturns422WithAnAccurateMessageForAnOverLongLicenceNumber}). Eight hex
     * characters are ample for uniqueness within one test container. */
    private Agent onboardAgent(UUID tenantId, String tag, UUID parentId) {
        PartyView party = verifiedParty(tenantId, tag);
        TenantContext.set(tenantId);
        String licenseNumber = "LIC-" + tag + "-" + UUID.randomUUID().toString().substring(0, 8);
        UUID agentId = distributionApi.onboardAgent(new DistributionApi.OnboardAgentRequest(
            party.partyId(), licenseNumber, LocalDate.now().plusYears(1), parentId),
            "staff-fixture").agentId();
        TenantContext.clear();
        return new Agent(agentId, party.partyId());
    }

    private void createPlan(UUID tenantId, UUID productId) {
        TenantContext.set(tenantId);
        distributionApi.approveCommissionPlan(distributionApi.createCommissionPlan(productId, List.of(
            new DistributionApi.CommissionRuleInput(TierType.FIRST_YEAR, new BigDecimal("0.10"), null, null)),
            "actuary").commissionPlanId(), "plan-approver");
        TenantContext.clear();
    }

    /** Issues a real policy so a real FIRST_YEAR accrual and its OPEN statement exist. */
    private UUID statementFor(UUID tenantId, UUID productId, UUID agentId, String tag) {
        TenantContext.set(tenantId);
        UUID productVersionId = productApi.getActiveSnapshot(productId, LocalDate.now()).productVersionId();
        PartyView policyholder = partyApi.registerIndividual("Distribution Contract Holder " + tag,
            LocalDate.of(1980, 6, 1), "+25577" + String.format("%07d", Math.abs((tag + tenantId).hashCode() % 10000000)),
            null, "test-agent");
        String policyNumber = policyApi.issuePolicy(null, new PolicyApi.IssueRequest(policyholder.partyId(),
            productId, productVersionId, new BigDecimal("2000000"), CURRENCY, new BigDecimal("100000.00"),
            CURRENCY, "MONTHLY", agentId, List.of(), "Distribution contract test"), "test-staff").policyNumber();
        // No commission statement exists until cover starts, so the lookup below finds nothing
        // without this.
        policyApi.activateOnFirstPremium(policyNumber);
        UUID statementId = commissionStatementRepository
            .findByTenantIdAndAgentIdOrderByPeriodDesc(tenantId, agentId).get(0).getStatementId();
        TenantContext.clear();
        return statementId;
    }

    private void closeStatement(UUID tenantId, UUID statementId) {
        transactionTemplate().executeWithoutResult(status -> {
            TenantContext.set(tenantId);
            CommissionStatement statement = commissionStatementRepository
                .findByStatementIdAndTenantId(statementId, tenantId).orElseThrow();
            statement.close(Instant.now());
            commissionStatementRepository.save(statement);
        });
        TenantContext.clear();
    }

    private static String onboardBody(UUID partyId, String licenseNumber) {
        return """
            {"partyId":"%s","licenseNumber":"%s","licenseExpiryDate":"%s"}
            """.formatted(partyId, licenseNumber, LocalDate.now().plusYears(1));
    }

    // ============================================================================================
    // POST /agents
    // ============================================================================================

    /** IFRS 17 I2: an agent is onboarded with its channel and branch, and its placement can be changed. */
    @Test
    void anAgentsPlacementGoesInOnboardingAndChangesThroughItsOwnEndpoint() throws Exception {
        UUID tenantId = UUID.randomUUID();
        PartyView party = verifiedParty(tenantId, "ONB-PLACE");

        String body = mockMvc.perform(post("/agents").with(financeStaffOf(tenantId))
                .header("Idempotency-Key", "ct-onb-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"partyId":"%s","licenseNumber":"LIC-CT-PLACE","licenseExpiryDate":"%s","salesChannel":"BROKER","homeBranch":"ARU"}
                    """.formatted(party.partyId(), LocalDate.now().plusYears(1))))
            .andExpect(status().isCreated())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.salesChannel").value("BROKER"))
            .andExpect(jsonPath("$.homeBranch").value("ARU"))
            .andReturn().getResponse().getContentAsString();
        String agentId = com.jayway.jsonpath.JsonPath.read(body, "$.agentId");

        mockMvc.perform(put("/agents/{agentId}/placement", agentId).with(financeStaffOf(tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"salesChannel":"BANCASSURANCE","homeBranch":"MOS"}"""))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.salesChannel").value("BANCASSURANCE"))
            .andExpect(jsonPath("$.homeBranch").value("MOS"));

        mockMvc.perform(put("/agents/{agentId}/placement", agentId).with(financeStaffOf(tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"salesChannel":"AGENT","homeBranch":"NOPE"}"""))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.detail").value("Unknown branch NOPE"));
    }

    @Test
    void onboardAgentReturns201ForAVerifiedParty() throws Exception {
        UUID tenantId = UUID.randomUUID();
        PartyView party = verifiedParty(tenantId, "ONB-201");

        mockMvc.perform(post("/agents").with(financeStaffOf(tenantId))
                .header("Idempotency-Key", "ct-onb-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(onboardBody(party.partyId(), "LIC-CT-ONB-201")))
            .andExpect(status().isCreated())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.licenseStatus").value("ACTIVE"))
            .andExpect(jsonPath("$.partyId").value(party.partyId().toString()));
    }

    @Test
    void onboardAgentReturns422WhenThePartyIsNotKycVerified() throws Exception {
        UUID tenantId = UUID.randomUUID();
        TenantContext.set(tenantId);
        PartyView unverified = partyApi.registerIndividual("Unverified Contract Agent", LocalDate.of(1985, 1, 1),
            "+255760000001", null, "test-agent");
        TenantContext.clear();

        mockMvc.perform(post("/agents").with(financeStaffOf(tenantId))
                .header("Idempotency-Key", "ct-onb-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(onboardBody(unverified.partyId(), "LIC-CT-ONB-422")))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.errorCode").value("DISTRIBUTION_VALIDATION_FAILED"))
            .andExpect(jsonPath("$.traceId").exists());
    }

    @Test
    void onboardAgentReturns422ForADuplicateLicenceNumber() throws Exception {
        UUID tenantId = UUID.randomUUID();
        PartyView first = verifiedParty(tenantId, "DUP-A");
        PartyView second = verifiedParty(tenantId, "DUP-B");
        mockMvc.perform(post("/agents").with(financeStaffOf(tenantId))
                .header("Idempotency-Key", "ct-onb-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(onboardBody(first.partyId(), "LIC-CT-DUPLICATE")))
            .andExpect(status().isCreated());

        // A 500 here would mean ux_agent_license's violation escaped as a raw
        // DataIntegrityViolationException instead of the mapped validation failure.
        mockMvc.perform(post("/agents").with(financeStaffOf(tenantId))
                .header("Idempotency-Key", "ct-onb-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(onboardBody(second.partyId(), "LIC-CT-DUPLICATE")))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.errorCode").value("DISTRIBUTION_VALIDATION_FAILED"));
    }

    /**
     * Regression guard for a real mislabeling bug this test class surfaced. {@code license_number}
     * is VARCHAR(50), and {@code onboardAgent}'s catch used to convert EVERY
     * {@code DataIntegrityViolationException} into "License number '...' is already in use in this
     * tenant" -- so an over-long licence reported a duplicate collision against a value nothing
     * had ever used. The catch is now narrowed to {@code ux_agent_license}, and length is checked
     * up front, so the message matches reality.
     */
    @Test
    void onboardAgentReturns422WithAnAccurateMessageForAnOverLongLicenceNumber() throws Exception {
        UUID tenantId = UUID.randomUUID();
        PartyView party = verifiedParty(tenantId, "ONB-LONG");
        String overLong = "LIC-" + "X".repeat(60);

        mockMvc.perform(post("/agents").with(financeStaffOf(tenantId))
                .header("Idempotency-Key", "ct-onb-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(onboardBody(party.partyId(), overLong)))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.errorCode").value("DISTRIBUTION_VALIDATION_FAILED"))
            // The load-bearing assertion: it must NOT claim the licence is already in use.
            .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("the maximum is 50")));
    }

    @Test
    void onboardAgentReturns403ForAnAgentToken() throws Exception {
        UUID tenantId = UUID.randomUUID();
        // Seeded REAL and valid, so a broken @PreAuthorize returns 201, not an incidental 422.
        PartyView party = verifiedParty(tenantId, "ONB-403");
        Agent caller = onboardAgent(tenantId, "ONB-403-CALLER", null);

        mockMvc.perform(post("/agents").with(agentOf(tenantId, caller.partyId()))
                .header("Idempotency-Key", "ct-onb-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(onboardBody(party.partyId(), "LIC-CT-ONB-403")))
            .andExpect(status().isForbidden());
    }

    @Test
    void onboardAgentReturns403ForStaffWithoutTheFinanceRole() throws Exception {
        UUID tenantId = UUID.randomUUID();
        PartyView party = verifiedParty(tenantId, "ONB-403-UW");

        mockMvc.perform(post("/agents").with(underwriterStaffOf(tenantId))
                .header("Idempotency-Key", "ct-onb-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(onboardBody(party.partyId(), "LIC-CT-ONB-403-UW")))
            .andExpect(status().isForbidden());
    }

    @Test
    void onboardAgentReturns400WhenTheIdempotencyKeyIsMissing() throws Exception {
        UUID tenantId = UUID.randomUUID();
        PartyView party = verifiedParty(tenantId, "ONB-400");

        // No isValid matcher: the SPEC declares Idempotency-Key required, so this request is
        // deliberately spec-invalid and isValid validates requests too. Status + errorCode only.
        mockMvc.perform(post("/agents").with(financeStaffOf(tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .content(onboardBody(party.partyId(), "LIC-CT-ONB-400")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    // ============================================================================================
    // GET /agents/{agentId} -- the object-level checks
    // ============================================================================================

    @Test
    void getAgentReturns200ForStaff() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent agent = onboardAgent(tenantId, "GET-STAFF", null);

        mockMvc.perform(get("/agents/{agentId}", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.agentId").value(agent.agentId().toString()));
    }

    /**
     * 2026-11-14: an underwriter may not read the agent register, but sees policies naming their selling agent -- so
     * who the agent is (client record, licence) comes from a names-only lookup. An agent keeps its own rules.
     */
    @Test
    void anyStaffMemberLearnsWhoAnAgentIsAndNothingMoreButAnAgentMayNotAsk() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent agent = onboardAgent(tenantId, "NAMES-1", null);

        mockMvc.perform(get("/agents/{agentId}", agent.agentId()).with(underwriterStaffOf(tenantId)))
            .andExpect(status().isForbidden());
        mockMvc.perform(get("/agents/{agentId}/name", agent.agentId()).with(underwriterStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.agentId").value(agent.agentId().toString()))
            .andExpect(jsonPath("$.partyId").value(agent.partyId().toString()))
            .andExpect(jsonPath("$.commissionPlanId").doesNotExist());
        mockMvc.perform(get("/agents/{agentId}/name", UUID.randomUUID()).with(underwriterStaffOf(tenantId)))
            .andExpect(status().isNotFound());
        mockMvc.perform(get("/agents/{agentId}/name", agent.agentId()).with(agentOf(tenantId, agent.partyId())))
            .andExpect(status().isForbidden());
    }

    @Test
    void getAgentReturns200ForTheAgentItself() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent agent = onboardAgent(tenantId, "GET-SELF", null);

        mockMvc.perform(get("/agents/{agentId}", agent.agentId()).with(agentOf(tenantId, agent.partyId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.agentId").value(agent.agentId().toString()));
    }

    @Test
    void getAgentReturns403ForAnUnrelatedAgentInTheSameTenant() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent target = onboardAgent(tenantId, "GET-403-TARGET", null);
        Agent stranger = onboardAgent(tenantId, "GET-403-STRANGER", null);

        // Both are real and in the SAME tenant, so a broken ownership check returns 200 here,
        // not a 404 that would pass for the wrong reason.
        mockMvc.perform(get("/agents/{agentId}", target.agentId()).with(agentOf(tenantId, stranger.partyId())))
            .andExpect(status().isForbidden());
    }

    @Test
    void getAgentReturns200ForASupervisorReadingItsOwnDescendant() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent supervisor = onboardAgent(tenantId, "SUP", null);
        Agent subordinate = onboardAgent(tenantId, "SUB", supervisor.agentId());

        mockMvc.perform(get("/agents/{agentId}", subordinate.agentId())
                .with(agentOf(tenantId, supervisor.partyId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.hierarchyParentId").value(supervisor.agentId().toString()));
    }

    @Test
    void getAgentReturns403ForASupervisorReadingOutsideItsOwnHierarchy() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent supervisor = onboardAgent(tenantId, "SUP-B", null);
        onboardAgent(tenantId, "SUB-B", supervisor.agentId());          // a real downline exists
        Agent otherBranch = onboardAgent(tenantId, "OTHER-BRANCH", null);

        // The caller IS a supervisor of someone -- just not of this agent. Without that, a check
        // that merely asked "does the caller have any downline?" would pass.
        mockMvc.perform(get("/agents/{agentId}", otherBranch.agentId())
                .with(agentOf(tenantId, supervisor.partyId())))
            .andExpect(status().isForbidden());
    }

    @Test
    void getAgentReturns404ForAnUnknownId() throws Exception {
        UUID tenantId = UUID.randomUUID();

        mockMvc.perform(get("/agents/{agentId}", UUID.randomUUID()).with(financeStaffOf(tenantId)))
            .andExpect(status().isNotFound())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.errorCode").value("AGENT_NOT_FOUND"));
    }

    @Test
    void getAgentReturns404NotForbiddenForAnAgentInAnotherTenant() throws Exception {
        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();
        Agent inTenantA = onboardAgent(tenantA, "XT-A", null);

        // 404, never 403: a 403 would confirm to tenant B that this id exists somewhere.
        mockMvc.perform(get("/agents/{agentId}", inTenantA.agentId()).with(financeStaffOf(tenantB)))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.errorCode").value("AGENT_NOT_FOUND"));
    }

    // ============================================================================================
    // GET /agents/me -- the caller's own agentId, since nothing else on the platform exposes it
    // ============================================================================================

    @Test
    void getOwnAgentProfileReturns200ForTheCallersOwnAgent() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent agent = onboardAgent(tenantId, "ME", null);

        mockMvc.perform(get("/agents/me").with(agentOf(tenantId, agent.partyId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.agentId").value(agent.agentId().toString()));
    }

    @Test
    void getOwnAgentProfileReturns404WhenThePartyIsNotAnAgent() throws Exception {
        UUID tenantId = UUID.randomUUID();
        // A real party with no AgentProfile at all -- proves this 404s rather than 500ing or
        // matching some unrelated agent.
        PartyView notAnAgent = verifiedParty(tenantId, "NOT-AN-AGENT");

        mockMvc.perform(get("/agents/me").with(agentOf(tenantId, notAnAgent.partyId())))
            .andExpect(status().isNotFound())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.errorCode").value("AGENT_NOT_FOUND"));
    }

    // ============================================================================================
    // GET /agents/me/team, and the hierarchy on commission reads
    // ============================================================================================

    @Test
    void getOwnTeamListsTheCallerFirstThenItsWholeDownlineAndNobodyElse() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent supervisor = onboardAgent(tenantId, "TEAM-SUP", null);
        Agent direct = onboardAgent(tenantId, "TEAM-DIRECT", supervisor.agentId());
        Agent indirect = onboardAgent(tenantId, "TEAM-INDIRECT", direct.agentId());
        Agent outsider = onboardAgent(tenantId, "TEAM-OUTSIDER", null);

        mockMvc.perform(get("/agents/me/team").with(agentOf(tenantId, supervisor.partyId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.length()").value(3))
            .andExpect(jsonPath("$[0].agentId").value(supervisor.agentId().toString()))
            .andExpect(jsonPath("$[0].displayName").value("Distribution Contract TEAM-SUP"))
            .andExpect(jsonPath("$[*].agentId").value(org.hamcrest.Matchers.containsInAnyOrder(
                supervisor.agentId().toString(), direct.agentId().toString(), indirect.agentId().toString())))
            .andExpect(jsonPath("$[*].agentId").value(org.hamcrest.Matchers.not(
                org.hamcrest.Matchers.hasItem(outsider.agentId().toString()))));
    }

    @Test
    void getOwnTeamForAnAgentWithNoDownlineListsOnlyItself() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent supervisor = onboardAgent(tenantId, "LEAF-SUP", null);
        Agent leaf = onboardAgent(tenantId, "LEAF", supervisor.agentId());

        // The supervisor is never in a downline agent's team.
        mockMvc.perform(get("/agents/me/team").with(agentOf(tenantId, leaf.partyId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].agentId").value(leaf.agentId().toString()))
            .andExpect(jsonPath("$[0].hierarchyParentId").value(supervisor.agentId().toString()));
    }

    /** 2026-11-08: the profile showed the supervisor as a raw id. Name, licence and phone; none at the top. */
    @Test
    void anAgentSeesWhoTheyReportToAndTheTopOfTheHierarchyReportsToNoOne() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent supervisor = onboardAgent(tenantId, "SUPV-TOP", null);
        Agent agent = onboardAgent(tenantId, "SUPV-BELOW", supervisor.agentId());

        mockMvc.perform(get("/agents/me/supervisor").with(agentOf(tenantId, agent.partyId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.agentId").value(supervisor.agentId().toString()))
            .andExpect(jsonPath("$.displayName").value("Distribution Contract SUPV-TOP"))
            .andExpect(jsonPath("$.licenseNumber").value(org.hamcrest.Matchers.startsWith("LIC-SUPV-TOP-")))
            .andExpect(jsonPath("$.phoneNumber").isNotEmpty());

        mockMvc.perform(get("/agents/me/supervisor").with(agentOf(tenantId, supervisor.partyId())))
            .andExpect(status().isNoContent());
    }

    @Test
    void getOwnTeamReturns404WhenThePartyIsNotAnAgent() throws Exception {
        UUID tenantId = UUID.randomUUID();
        PartyView notAnAgent = verifiedParty(tenantId, "TEAM-NOT-AGENT");

        mockMvc.perform(get("/agents/me/team").with(agentOf(tenantId, notAnAgent.partyId())))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.errorCode").value("AGENT_NOT_FOUND"));
    }

    @Test
    void getOwnTeamReturns403ForStaff() throws Exception {
        UUID tenantId = UUID.randomUUID();
        onboardAgent(tenantId, "TEAM-STAFF", null);   // a real agent exists; staff still has no team

        mockMvc.perform(get("/agents/me/team").with(financeStaffOf(tenantId)))
            .andExpect(status().isForbidden());
    }

    @Test
    void aSupervisorReadsADownlineAgentsStatementsAndLines() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-SUPREAD");
        createPlan(tenantId, productId);
        Agent supervisor = onboardAgent(tenantId, "SUPREAD-SUP", null);
        Agent downline = onboardAgent(tenantId, "SUPREAD-SUB", supervisor.agentId());
        UUID statementId = statementFor(tenantId, productId, downline.agentId(), "SUPREAD");

        mockMvc.perform(get("/agents/{agentId}/commission-statements", downline.agentId())
                .with(agentOf(tenantId, supervisor.partyId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].statementId").value(statementId.toString()));
        mockMvc.perform(get("/agents/{agentId}/commission-statements/{statementId}/accruals",
                    downline.agentId(), statementId)
                .with(agentOf(tenantId, supervisor.partyId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].clientName").value("Distribution Contract Holder SUPREAD"));
    }

    @Test
    void aDownlineAgentCannotReadItsSupervisorsCommission() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-UPREAD");
        createPlan(tenantId, productId);
        Agent supervisor = onboardAgent(tenantId, "UPREAD-SUP", null);
        Agent downline = onboardAgent(tenantId, "UPREAD-SUB", supervisor.agentId());
        UUID supervisorsStatement = statementFor(tenantId, productId, supervisor.agentId(), "UPREAD");

        mockMvc.perform(get("/agents/{agentId}/commission-statements", supervisor.agentId())
                .with(agentOf(tenantId, downline.partyId())))
            .andExpect(status().isForbidden());
        mockMvc.perform(get("/agents/{agentId}/commission-statements/{statementId}/accruals",
                    supervisor.agentId(), supervisorsStatement)
                .with(agentOf(tenantId, downline.partyId())))
            .andExpect(status().isForbidden());
    }

    @Test
    void getOwnAgentProfileReturns403ForStaff() throws Exception {
        // Staff has no "own agent" concept -- unlike GET /agents/{agentId}, which staff reads
        // freely, this endpoint is agents-realm only.
        UUID tenantId = UUID.randomUUID();

        mockMvc.perform(get("/agents/me").with(financeStaffOf(tenantId)))
            .andExpect(status().isForbidden());
    }

    // ============================================================================================
    // GET /agents/{agentId}/commission-plan
    // ============================================================================================

    @Test
    void getApplicablePlanReturns200WithItsRules() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-PLAN");
        createPlan(tenantId, productId);
        Agent agent = onboardAgent(tenantId, "PLAN-200", null);

        mockMvc.perform(get("/agents/{agentId}/commission-plan", agent.agentId())
                .param("productId", productId.toString())
                .with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            // Paired with isValid because rate is a DECIMAL STRING in the spec: isValid does not
            // enforce primitive JSON types, so a bare number here would otherwise pass.
            .andExpect(SpecTypeConformance.matchesDeclaredTypes(SPEC_PATH, "CommissionPlanView"))
            .andExpect(jsonPath("$.rules[0].tierType").value("FIRST_YEAR"))
            .andExpect(jsonPath("$.rules[0].rate").value("0.1000"));
    }

    @Test
    void getApplicablePlanReturns404WhenNoPlanApplies() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-NOPLAN");
        Agent agent = onboardAgent(tenantId, "PLAN-404", null);

        mockMvc.perform(get("/agents/{agentId}/commission-plan", agent.agentId())
                .param("productId", productId.toString())
                .with(financeStaffOf(tenantId)))
            .andExpect(status().isNotFound())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.errorCode").value("COMMISSION_PLAN_NOT_FOUND"));
    }

    // ============================================================================================
    // GET /agents/{agentId}/commission-statements
    // ============================================================================================

    @Test
    void listStatementsReturns200AndThePeriodFilterGenuinelyNarrows() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-STMT");
        createPlan(tenantId, productId);
        Agent agent = onboardAgent(tenantId, "STMT-200", null);
        statementFor(tenantId, productId, agent.agentId(), "STMT-200");

        mockMvc.perform(get("/agents/{agentId}/commission-statements", agent.agentId())
                .with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(SpecTypeConformance.matchesDeclaredTypes(SPEC_PATH, "CommissionStatementView"))
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].totalAmount.amount").value("10000.00"))
            .andExpect(jsonPath("$[0].status").value("OPEN"));

        mockMvc.perform(get("/agents/{agentId}/commission-statements", agent.agentId())
                .param("period", YearMonth.now().toString())
                .with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1));

        // The falsifiable half -- a filter that ignored its argument would still return the row.
        mockMvc.perform(get("/agents/{agentId}/commission-statements", agent.agentId())
                .param("period", "1999-01")
                .with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(0));
    }

    /**
     * Whole-branch review finding, confirmed before being fixed: {@code
     * DistributionApi.listAccruals(UUID statementId)} takes no {@code agentId} at all, and the
     * controller checks only that the CALLER may read the path's {@code agentId} -- it never
     * checks that the {@code statementId} in the same path actually belongs to that agent. So any
     * agent (or supervisor, or staff token) who can read their OWN record could pair their own
     * valid {@code agentId} with a DIFFERENT agent's real {@code statementId} and read that
     * agent's commission line items -- policy number, tier, amount -- same-tenant IDOR via a
     * path that merely nests one resource under another without verifying the nesting.
     */
    @Test
    void listAccrualsReturns404WhenTheStatementBelongsToADifferentAgent() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-IDOR");
        createPlan(tenantId, productId);
        Agent owner = onboardAgent(tenantId, "IDOR-OWNER", null);
        Agent caller = onboardAgent(tenantId, "IDOR-CALLER", null);
        UUID ownersStatementId = statementFor(tenantId, productId, owner.agentId(), "IDOR-OWNER");

        // caller reads its OWN agentId (a legitimate 200 for the agentId check alone) but asks
        // for OWNER's real statementId nested underneath it.
        mockMvc.perform(get("/agents/{agentId}/commission-statements/{statementId}/accruals",
                    caller.agentId(), ownersStatementId)
                .with(financeStaffOf(tenantId)))
            .andExpect(status().isNotFound());

        // Same probe from the agent realm too -- caller reading its own record, someone else's
        // statement id.
        mockMvc.perform(get("/agents/{agentId}/commission-statements/{statementId}/accruals",
                    caller.agentId(), ownersStatementId)
                .with(agentOf(tenantId, caller.partyId())))
            .andExpect(status().isNotFound());
    }

    @Test
    void listAccrualsReturns200WithTheLineItems() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-ACCR");
        createPlan(tenantId, productId);
        Agent agent = onboardAgent(tenantId, "ACCR-200", null);
        UUID statementId = statementFor(tenantId, productId, agent.agentId(), "ACCR-200");

        mockMvc.perform(get("/agents/{agentId}/commission-statements/{statementId}/accruals",
                    agent.agentId(), statementId)
                .with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(SpecTypeConformance.matchesDeclaredTypes(SPEC_PATH, "CommissionAccrualView"))
            .andExpect(jsonPath("$[0].tierType").value("FIRST_YEAR"))
            .andExpect(jsonPath("$[0].amount.amount").value("10000.00"))
            .andExpect(jsonPath("$[0].reversesAccrualId").doesNotExist())
            // Agent commission view: the line names its client, its product and the day it was booked.
            .andExpect(jsonPath("$[0].clientName").value("Distribution Contract Holder ACCR-200"))
            .andExpect(jsonPath("$[0].clientPartyId").isString())
            .andExpect(jsonPath("$[0].productName").value("Distribution Contract Product DIST-CT-ACCR"))
            .andExpect(jsonPath("$[0].productId").value(productId.toString()))
            .andExpect(jsonPath("$[0].accruedOn").value(
                LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam")).toString()));
    }

    // ============================================================================================
    // PUT /agents/{agentId}/commission-rate, GET /commission-accruals
    // ============================================================================================

    /** A per-lender rate, typed as a percentage and stored as the fraction the calculator uses. */
    @Test
    void setCommissionRateReturns200WithThePlanNowAttached() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-RATE");
        Agent agent = onboardAgent(tenantId, "RATE-200", null);

        String body = mockMvc.perform(put("/agents/{agentId}/commission-rate", agent.agentId())
                .with(financeStaffOf(tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"productId\":\"" + productId + "\",\"ratePercent\":\"12.5\"}"))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.status").value("PROPOSED"))
            .andExpect(jsonPath("$.rules[0].tierType").value("FIRST_YEAR"))
            .andExpect(jsonPath("$.rules[0].rate").value("0.1250"))
            .andReturn().getResponse().getContentAsString();

        // Not this agent's until a second person approves it (finding 190).
        mockMvc.perform(get("/agents/{agentId}/commission-plan", agent.agentId())
                .queryParam("productId", productId.toString())
                .with(financeStaffOf(tenantId)))
            .andExpect(status().isNotFound());
        String planId = com.jayway.jsonpath.JsonPath.read(body, "$.planId");
        mockMvc.perform(post("/commission-plans/{planId}/approval", planId).with(secondFinanceStaffOf(tenantId)))
            .andExpect(status().isOk());

        // And then it is the plan that applies to this agent.
        mockMvc.perform(get("/agents/{agentId}/commission-plan", agent.agentId())
                .queryParam("productId", productId.toString())
                .with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.rules[0].rate").value("0.1250"));
    }

    /** Deciding how much commission is owed is finance's, not any staff member's. */
    @Test
    void setCommissionRateReturns403ForAnUnderwriter() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-RATE-403");
        Agent agent = onboardAgent(tenantId, "RATE-403", null);

        mockMvc.perform(put("/agents/{agentId}/commission-rate", agent.agentId())
                .with(underwriterStaffOf(tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"productId\":\"" + productId + "\",\"ratePercent\":\"10\"}"))
            .andExpect(status().isForbidden())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH));
    }

    @Test
    void listAccrualsForAPolicyReturnsWhatItHasEarned() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-POLACCR");
        createPlan(tenantId, productId);
        Agent agent = onboardAgent(tenantId, "POLACCR", null);
        UUID statementId = statementFor(tenantId, productId, agent.agentId(), "POLACCR");
        TenantContext.set(tenantId);
        String policyNumber = distributionApi.listAccruals(statementId).get(0).policyNumber();
        TenantContext.clear();

        mockMvc.perform(get("/commission-accruals").queryParam("policyNumber", policyNumber)
                .with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(SpecTypeConformance.matchesDeclaredTypes(SPEC_PATH, "CommissionAccrualView"))
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].policyNumber").value(policyNumber))
            .andExpect(jsonPath("$[0].agentId").value(agent.agentId().toString()));
    }

    // ============================================================================================
    // POST /commission-plans
    // ============================================================================================

    @Test
    void createCommissionPlanReturns201() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-CREATE");

        mockMvc.perform(post("/commission-plans").with(financeStaffOf(tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"productId":"%s","rules":[{"tierType":"FIRST_YEAR","rate":"0.10"}]}
                    """.formatted(productId)))
            .andExpect(status().isCreated())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(SpecTypeConformance.matchesDeclaredTypes(SPEC_PATH, "CommissionPlanView"))
            .andExpect(jsonPath("$.status").value("PROPOSED"))
            .andExpect(jsonPath("$.proposedBy").value("finance-officer"));
    }

    /** Finding 190 (2026-11-12): a plan earns nothing until a second person approves it. */
    @Test
    void aProposedPlanIsApprovedByASecondPersonNotItsProposer() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-APPROVE");
        String planId = proposePlan(tenantId, productId);

        mockMvc.perform(get("/commission-plans/proposed").with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$[0].planId").value(planId));

        mockMvc.perform(post("/commission-plans/{planId}/approval", planId).with(financeStaffOf(tenantId)))
            .andExpect(status().isConflict()) // its proposer, without commission.approve-own
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH));
        mockMvc.perform(post("/commission-plans/{planId}/approval", planId).with(underwriterStaffOf(tenantId)))
            .andExpect(status().isForbidden());

        mockMvc.perform(post("/commission-plans/{planId}/approval", planId).with(secondFinanceStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.decidedBy").value("finance-officer-2"));

        mockMvc.perform(post("/commission-plans/{planId}/approval", planId).with(secondFinanceStaffOf(tenantId)))
            .andExpect(status().isUnprocessableEntity()); // decided already
    }

    @Test
    void aProposedPlanIsRejectedWithAReasonAndItsProposerMayWithdrawIt() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-REJECT");
        String planId = proposePlan(tenantId, productId);

        mockMvc.perform(post("/commission-plans/{planId}/rejection", planId).with(secondFinanceStaffOf(tenantId))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\" \"}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/commission-plans/{planId}/rejection", planId).with(financeStaffOf(tenantId))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Rate typed wrong\"}"))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.status").value("REJECTED"))
            .andExpect(jsonPath("$.decisionReason").value("Rate typed wrong"));
    }

    private String proposePlan(UUID tenantId, UUID productId) throws Exception {
        String body = mockMvc.perform(post("/commission-plans").with(financeStaffOf(tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"productId":"%s","rules":[{"tierType":"FIRST_YEAR","rate":"0.10"}]}
                    """.formatted(productId)))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$.planId");
    }

    @Test
    void createCommissionPlanReturns422ForAThresholdBonusRule() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-TB");

        mockMvc.perform(post("/commission-plans").with(financeStaffOf(tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"productId":"%s","rules":[{"tierType":"THRESHOLD_BONUS","rate":"0.10"}]}
                    """.formatted(productId)))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.errorCode").value("DISTRIBUTION_VALIDATION_FAILED"));
    }

    @Test
    void createCommissionPlanReturns422ForARuleWithBothRateAndFlatAmount() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-BOTH");

        mockMvc.perform(post("/commission-plans").with(financeStaffOf(tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"productId":"%s","rules":[{"tierType":"FIRST_YEAR","rate":"0.10",
                     "flatAmount":{"amount":"5000.00","currencyCode":"TZS"}}]}
                    """.formatted(productId)))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.errorCode").value("DISTRIBUTION_VALIDATION_FAILED"));
    }

    @Test
    void createCommissionPlanReturns403ForStaffWithoutTheFinanceRole() throws Exception {
        UUID tenantId = UUID.randomUUID();
        // A REAL product with an active version, so a broken gate returns 201, not a 404.
        UUID productId = createActiveProduct(tenantId, "DIST-CT-403");

        mockMvc.perform(post("/commission-plans").with(underwriterStaffOf(tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"productId":"%s","rules":[{"tierType":"FIRST_YEAR","rate":"0.10"}]}
                    """.formatted(productId)))
            .andExpect(status().isForbidden());
    }

    // ============================================================================================
    // POST .../payout
    // ============================================================================================

    @Test
    void requestPayoutReturns202ForAClosedStatement() throws Exception {
        wireMock.stubFor(WireMock.post(urlPathEqualTo("/disburse")).willReturn(okJson(
            "{\"status\":\"ACCEPTED\",\"gatewayReference\":\"MM-CT-PAYOUT\"}")));
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-PAYOUT");
        createPlan(tenantId, productId);
        Agent agent = onboardAgent(tenantId, "PAYOUT-202", null);
        UUID statementId = statementFor(tenantId, productId, agent.agentId(), "PAYOUT-202");
        closeStatement(tenantId, statementId);

        mockMvc.perform(post("/agents/{agentId}/commission-statements/{statementId}/payout",
                    agent.agentId(), statementId)
                .with(financeStaffOf(tenantId))
                .header("Idempotency-Key", "ct-payout-" + statementId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"payeeRef\":\"MPESA-0715000001\"}"))
            .andExpect(status().isAccepted())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH));

        // Money movement step 4: asked, not yet sent -- a second person releases it.
        wireMock.verify(exactly(0), postRequestedFor(urlPathEqualTo("/disburse")));
        mockMvc.perform(post("/commission-statements/{statementId}/payout-approval", statementId)
                .with(financeStaffOf(tenantId)))
            .andExpect(status().isConflict()); // the person who asked, without payouts.approve-own
        mockMvc.perform(post("/commission-statements/{statementId}/payout-approval", statementId)
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_STAFF"), new SimpleGrantedAuthority("ROLE_ADMIN"))
                    .jwt(builder -> builder.subject("admin-approver").claim("tenant_id", tenantId.toString()))))
            .andExpect(status().isAccepted())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.status").value("PAYOUT_REQUESTED"));

        // The chain behind the 202 really ran -- without this the endpoint would answer 202 even
        // with payment entirely broken, since its listener swallows its own failures.
        wireMock.verify(exactly(1), postRequestedFor(urlPathEqualTo("/disburse")));
    }

    @Test
    void requestPayoutReturns409ForAStatementStillOpen() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-409");
        createPlan(tenantId, productId);
        Agent agent = onboardAgent(tenantId, "PAYOUT-409", null);
        UUID statementId = statementFor(tenantId, productId, agent.agentId(), "PAYOUT-409");
        // Deliberately NOT closed.

        mockMvc.perform(post("/agents/{agentId}/commission-statements/{statementId}/payout",
                    agent.agentId(), statementId)
                .with(financeStaffOf(tenantId))
                .header("Idempotency-Key", "ct-payout-" + statementId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"payeeRef\":\"MPESA-0715000002\"}"))
            .andExpect(status().isConflict())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.errorCode").value("DISTRIBUTION_INVALID_STATE"));

        wireMock.verify(exactly(0), postRequestedFor(urlPathEqualTo("/disburse")));
    }

    @Test
    void requestPayoutReturns400WhenTheIdempotencyKeyIsMissing() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-PAYOUT-400");
        createPlan(tenantId, productId);
        Agent agent = onboardAgent(tenantId, "PAYOUT-400", null);
        UUID statementId = statementFor(tenantId, productId, agent.agentId(), "PAYOUT-400");
        closeStatement(tenantId, statementId);

        // Spec-invalid request (the header is declared required), so no isValid matcher here.
        mockMvc.perform(post("/agents/{agentId}/commission-statements/{statementId}/payout",
                    agent.agentId(), statementId)
                .with(financeStaffOf(tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"payeeRef\":\"MPESA-0715000003\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));

        // The statement must be untouched and the rail unreached -- a 400 that had already moved
        // the statement to PAYOUT_REQUESTED would be worse than no validation at all.
        wireMock.verify(exactly(0), postRequestedFor(urlPathEqualTo("/disburse")));
    }

    /**
     * Same consistency fix as {@code listAccrualsReturns404WhenTheStatementBelongsToADifferentAgent}:
     * the path's {@code agentId} and {@code statementId} must actually go together, or a
     * fat-fingered {@code agentId} would silently pay out a different agent's money.
     */
    @Test
    void requestPayoutReturns404WhenTheStatementBelongsToADifferentAgent() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-PAYOUT-IDOR");
        createPlan(tenantId, productId);
        Agent owner = onboardAgent(tenantId, "PAYOUT-IDOR-OWNER", null);
        Agent other = onboardAgent(tenantId, "PAYOUT-IDOR-OTHER", null);
        UUID ownersStatementId = statementFor(tenantId, productId, owner.agentId(), "PAYOUT-IDOR-OWNER");
        closeStatement(tenantId, ownersStatementId);

        mockMvc.perform(post("/agents/{agentId}/commission-statements/{statementId}/payout",
                    other.agentId(), ownersStatementId)
                .with(financeStaffOf(tenantId))
                .header("Idempotency-Key", "ct-payout-idor-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"payeeRef\":\"MPESA-0715000099\"}"))
            .andExpect(status().isNotFound());

        // And the owner's statement must be untouched -- still CLOSED and payable, not silently
        // consumed by the mismatched request.
        TenantContext.set(tenantId);
        assertThat(commissionStatementRepository.findByStatementIdAndTenantId(ownersStatementId, tenantId)
            .orElseThrow().getStatus()).isEqualTo(StatementStatus.CLOSED);
        TenantContext.clear();
    }

    @Test
    void requestPayoutReturns403ForAnAgentToken() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = createActiveProduct(tenantId, "DIST-CT-PAYOUT-403");
        createPlan(tenantId, productId);
        Agent agent = onboardAgent(tenantId, "PAYOUT-403", null);
        UUID statementId = statementFor(tenantId, productId, agent.agentId(), "PAYOUT-403");
        closeStatement(tenantId, statementId);

        // The agent's OWN statement, genuinely payable -- so this 403 is about the role gate, not
        // about the resource being missing or in the wrong state. An agent must not pay itself.
        mockMvc.perform(post("/agents/{agentId}/commission-statements/{statementId}/payout",
                    agent.agentId(), statementId)
                .with(agentOf(tenantId, agent.partyId()))
                .header("Idempotency-Key", "ct-payout-" + statementId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"payeeRef\":\"MPESA-0715000004\"}"))
            .andExpect(status().isForbidden());

        wireMock.verify(exactly(0), postRequestedFor(urlPathEqualTo("/disburse")));
    }

    // --- suspend/reactivate: AgentProfile.setLicenseStatus has existed since M7 with no caller
    // anywhere on the platform -- these are the falsifiable proof that the real gap is closed. ---

    @Test
    void suspendAgentMatchesOpenApiContractAndTransitionsToSuspended() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent agent = onboardAgent(tenantId, "SUSPEND-OK", null);

        mockMvc.perform(post("/agents/{agentId}/suspend", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.licenseStatus").value("SUSPENDED"));
    }

    @Test
    void suspendAgentRejectsAnAlreadySuspendedAgentWith409() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent agent = onboardAgent(tenantId, "SUSPEND-409", null);
        mockMvc.perform(post("/agents/{agentId}/suspend", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(status().isOk());

        mockMvc.perform(post("/agents/{agentId}/suspend", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("DISTRIBUTION_INVALID_STATE"));
    }

    @Test
    void suspendAgentRejectsStaffWithoutTheFinanceRoleWith403() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent agent = onboardAgent(tenantId, "SUSPEND-403", null);

        mockMvc.perform(post("/agents/{agentId}/suspend", agent.agentId()).with(underwriterStaffOf(tenantId)))
            .andExpect(status().isForbidden());
    }

    @Test
    void reactivateAgentMatchesOpenApiContractAndTransitionsBackToActive() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent agent = onboardAgent(tenantId, "REACTIVATE-OK", null);
        mockMvc.perform(post("/agents/{agentId}/suspend", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(status().isOk());

        mockMvc.perform(post("/agents/{agentId}/reactivate", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.licenseStatus").value("ACTIVE"));
    }

    @Test
    void reactivateAgentRejectsAnAlreadyActiveAgentWith409() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent agent = onboardAgent(tenantId, "REACTIVATE-409", null);

        mockMvc.perform(post("/agents/{agentId}/reactivate", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("DISTRIBUTION_INVALID_STATE"));
    }

    // --- agent logins (2026-10-28) ---------------------------------------------------------------

    /** An agent with only a phone: the login is the phone number, and with no SMS gateway in the test the one-time
     * password comes back once to hand over, with the reason. */
    @Test
    void staffGiveAnActiveAgentALoginAndTheFirstPasswordReachesThem() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent agent = onboardAgent(tenantId, "LOGIN-GIVE", null);
        org.mockito.Mockito.when(agentLogins.create(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.isNull(),
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(tenantId),
            org.mockito.ArgumentMatchers.eq(agent.partyId()))).thenReturn("kc-agent-1");

        mockMvc.perform(get("/agents/{agentId}/login", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("NONE"))
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH));

        mockMvc.perform(post("/agents/{agentId}/login", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.login.status").value("OPEN"))
            .andExpect(jsonPath("$.login.username").value(org.hamcrest.Matchers.startsWith("+25576")))
            .andExpect(jsonPath("$.login.delivery").value("SMS_PASSWORD"))
            .andExpect(jsonPath("$.temporaryPassword").isNotEmpty())
            .andExpect(jsonPath("$.notice").value(org.hamcrest.Matchers.startsWith("The text was not sent")))
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH));
        org.mockito.Mockito.verify(agentLogins).setTemporaryPassword(org.mockito.ArgumentMatchers.eq("kc-agent-1"),
            org.mockito.ArgumentMatchers.anyString());

        // One login per agent: a second is a conflict, not a second user.
        mockMvc.perform(post("/agents/{agentId}/login", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("DISTRIBUTION_INVALID_STATE"));
        // Someone who cannot manage agents cannot give one.
        mockMvc.perform(post("/agents/{agentId}/login", agent.agentId()).with(underwriterStaffOf(tenantId)))
            .andExpect(status().isForbidden());
    }

    /** The login follows the agent: suspended, it is closed and they are signed out; reactivated, it opens again. A
     * login staff closed themselves stays closed. */
    @Test
    void suspendingAnAgentClosesTheirLoginAndReactivatingOpensIt() throws Exception {
        UUID tenantId = UUID.randomUUID();
        Agent agent = onboardAgent(tenantId, "LOGIN-SUSP", null);
        org.mockito.Mockito.when(agentLogins.create(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(tenantId),
            org.mockito.ArgumentMatchers.eq(agent.partyId()))).thenReturn("kc-agent-2");
        mockMvc.perform(post("/agents/{agentId}/login", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(status().isOk());

        mockMvc.perform(post("/agents/{agentId}/suspend", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(status().isOk());
        mockMvc.perform(get("/agents/{agentId}/login", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(jsonPath("$.status").value("SUSPENDED"));
        org.mockito.Mockito.verify(agentLogins).setEnabled("kc-agent-2", false);

        mockMvc.perform(post("/agents/{agentId}/reactivate", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(status().isOk());
        mockMvc.perform(get("/agents/{agentId}/login", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(jsonPath("$.status").value("OPEN"));
        org.mockito.Mockito.verify(agentLogins).setEnabled("kc-agent-2", true);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/agents/{agentId}/login", agent.agentId())
                .with(financeStaffOf(tenantId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CLOSED"))
            .andExpect(jsonPath("$.closedBy").value("finance-officer"));
        mockMvc.perform(post("/agents/{agentId}/suspend", agent.agentId()).with(financeStaffOf(tenantId)));
        mockMvc.perform(post("/agents/{agentId}/reactivate", agent.agentId()).with(financeStaffOf(tenantId)));
        mockMvc.perform(get("/agents/{agentId}/login", agent.agentId()).with(financeStaffOf(tenantId)))
            .andExpect(jsonPath("$.status").value("CLOSED"));
    }
}

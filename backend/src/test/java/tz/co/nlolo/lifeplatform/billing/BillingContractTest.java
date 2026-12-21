package tz.co.nlolo.lifeplatform.billing;

import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.SpecTypeConformance;
import tz.co.nlolo.lifeplatform.TenantContext;
import tz.co.nlolo.lifeplatform.billing.domain.FieldReceipt;
import tz.co.nlolo.lifeplatform.billing.infrastructure.FieldReceiptRepository;
import com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers;
import com.jayway.jsonpath.JsonPath;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP-level contract coverage for {@code BillingController}/{@code BillingSyncController}
 * against {@code api/openapi/openapi-billing.yaml} -- the falsifiability gate for Tasks 3-6,
 * mirroring the role {@code PolicyLoanContractTest} played for M3's {@code policyloan}.
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(classes = Application.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class BillingContractTest {

    @Autowired private DataSource dataSource;

    private static final String SPEC_PATH = "api/openapi/openapi-billing.yaml";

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
            "db-migrations/refdata/V3__seed_billing_parameters.sql",
            "db-migrations/refdata/V8__ifrs17_branches_and_channels.sql",
            "db-migrations/refdata/V9__journal_reason_codes.sql",
            "db-migrations/policyloan/V1__create_policyloan_schema.sql",
            "db-migrations/policyloan/V3__money_check_constraints.sql",
            "db-migrations/policyloan/V7__q4_2026_partitions.sql",
            "db-migrations/policyloan/V8__interest_month_published.sql",
            "db-migrations/policyloan/V9__payout_approval.sql",
            "db-migrations/billing/V1__create_billing_schema.sql",
            "db-migrations/billing/V2__grants_rls_money_checks_and_notification_columns.sql",
            "db-migrations/billing/V19__agent_cash.sql", "db-migrations/billing/V20__collection_action.sql",
            // M5 (Task 7) addition: PremiumInvoice now maps amount_paid -- every JPA insert
            // issuePolicy's billing.PolicyEventListener -> generateInvoicesAhead chain triggers
            // for this class's own fixtures would otherwise fail against a table missing this
            // column.
            "db-migrations/billing/V3__amount_paid.sql",
            "db-migrations/billing/V5__single_premium_invoice.sql",
            "db-migrations/billing/V6__premium_credit.sql",
            "db-migrations/billing/V7__policy_inception_invoice.sql",
            "db-migrations/billing/V8__schedule_premium_paying_until.sql",
            "db-migrations/billing/V10__premium_receipt.sql",
            "db-migrations/billing/V11__premium_in_advance.sql", "db-migrations/billing/V12__schedule_anchor_date.sql", "db-migrations/billing/V13__credit_refund_payout.sql",
            "db-migrations/billing/V14__policy_balance.sql",
            "db-migrations/billing/V15__balance_withdrawal.sql",
            "db-migrations/billing/V16__deposit_reversal.sql",
            "db-migrations/billing/V17__lender_refund_approval.sql", "db-migrations/billing/V18__waiver_count.sql",
            "db-migrations/audit/V1__create_audit_schema.sql",
            "db-migrations/audit/V2__rls_fail_closed.sql",
            "db-migrations/audit/V3__q4_2026_partitions.sql",
            // Real agents (2026-10-27): an agent acts only on their own book, so the agent calls here are an
            // onboarded agent of record acting on their own policies.
            "db-migrations/distribution/V1__create_distribution_schema.sql",
            "db-migrations/distribution/V2__grants_rls_money_checks_projection_and_statement_lifecycle.sql",
            "db-migrations/distribution/V5__agent_channel_and_home_branch.sql",
            "db-migrations/distribution/V6__commission_withholding.sql",
            "db-migrations/distribution/V7__projection_policyholder.sql",
            "db-migrations/distribution/V8__agent_login.sql", "db-migrations/distribution/V9__credit_life_pending_commission.sql", "db-migrations/distribution/V10__scheme_premium_may_be_nil.sql",
            "db-migrations/distribution/V11__commission_payout_approval.sql", "db-migrations/distribution/V12__plan_needs_approval.sql",
            "db-migrations/distribution/V13__login_user_id.sql", "db-migrations/distribution/V14__education_commission.sql");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private tz.co.nlolo.lifeplatform.party.api.PartyApi partyApi;
    @Autowired private tz.co.nlolo.lifeplatform.distribution.api.DistributionApi distributionApi;
    @Autowired private FieldReceiptRepository fieldReceiptRepository;
    @Autowired private tz.co.nlolo.lifeplatform.policy.api.PolicyApi policyApi;

    @AfterEach
    void clearTenant() { TenantContext.clear(); }

    private record Fixture(UUID tenantId, String policyNumber, UUID policyholderPartyId, UUID agentId,
                           UUID agentPartyId) {}

    /**
     * Full-HTTP fixture chain (register applicant -> publish product -> open underwriting case ->
     * manual-issue with an explicit premiumAmount), mirroring
     * {@code PolicyLoanContractTest.issuePolicyWithCashValue}'s own chain. Manual issuance (not
     * automatic, via a submitted assessment) is used specifically so this test controls the
     * premium amount directly rather than depending on TZ_BASE_PREMIUM_RATE_PER_MILLE's
     * placeholder rate -- billing's schedule/invoice generation reacts identically to
     * policy.PolicyIssued regardless of which issuance path produced it.
     */
    private Fixture issuePolicy(String productCode) throws Exception {
        UUID tenantId = UUID.randomUUID();
        String applicantResponse = mockMvc.perform(post("/parties/individuals")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_STAFF"))
                    .jwt(builder -> builder.claim("tenant_id", tenantId.toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"fullName":"Billing Contract Applicant","dateOfBirth":"1990-01-01","contactInfo":{"phoneNumber":"+255713%06d"}}
                    """.formatted(Math.abs(productCode.hashCode() % 1000000))))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID applicantId = UUID.fromString(JsonPath.read(applicantResponse, "$.partyId"));

        String productResponse = mockMvc.perform(post("/products")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_STAFF"), new SimpleGrantedAuthority("ROLE_ADMIN"))
                    .jwt(builder -> builder.claim("tenant_id", tenantId.toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"productCode":"%s","productName":"Billing Contract Product","category":"TERM_LIFE","portfolioCode":"TERM","defaultCurrency":"TZS"}
                    """.formatted(productCode)))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String productId = JsonPath.read(productResponse, "$.productId");

        mockMvc.perform(post("/products/" + productId + "/versions")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_STAFF"), new SimpleGrantedAuthority("ROLE_ADMIN"))
                    .jwt(builder -> builder.claim("tenant_id", tenantId.toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"ifrsMeasurementModel":"PAA","effectiveDate":"2026-01-01",
                     "payoutTerms":{"freeLookDays":15},"tiraFiling":{"reference":"TIRA/TEST/0001","approvalDate":"2020-01-01"},
                     "ratingTable":[{"factorType":"AGE","band":"30-39","multiplier":1.0,"ageFrom":30,"ageTo":39},{"factorType":"SUM_ASSURED_BAND","band":"LOW","multiplier":1.0}],
                     "benefitSchedule":[{"benefitType":"DEATH","calculationMethod":"SUM_ASSURED"}]}
                    """))
            .andExpect(status().isCreated());

        String snapshotResponse = mockMvc.perform(get("/products/" + productId + "/active-snapshot")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_STAFF"))
                    .jwt(builder -> builder.claim("tenant_id", tenantId.toString()))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String productVersionId = JsonPath.read(snapshotResponse, "$.productVersionId");

        String caseResponse = mockMvc.perform(post("/underwriting/cases")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_AGENTS"))
                    .jwt(builder -> builder.claim("tenant_id", tenantId.toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"applicantPartyId":"%s","productId":"%s","productVersionId":"%s","sumAssured":{"amount":"1000000.00","currencyCode":"TZS"}}
                    """.formatted(applicantId, productId, productVersionId)))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String caseId = JsonPath.read(caseResponse, "$.caseId");

        TenantContext.set(tenantId);
        var agentParty = partyApi.registerIndividual("Billing Contract Agent", java.time.LocalDate.of(1980, 1, 1),
            "+255714" + String.format("%06d", Math.abs(productCode.hashCode() % 1000000)), null, "test-fixture");
        partyApi.submitKycEvidence(agentParty.partyId(), tz.co.nlolo.lifeplatform.party.api.KycStatus.VERIFIED,
            "doc-agent", "kyc-officer");
        var agent = distributionApi.onboardAgent(new tz.co.nlolo.lifeplatform.distribution.api.DistributionApi.OnboardAgentRequest(
            agentParty.partyId(), "LIC-" + productCode, java.time.LocalDate.now().plusYears(1), null), "staff-1");
        TenantContext.clear();

        String policyResponse = mockMvc.perform(post("/policies/manual-issue")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_STAFF"))
                    .jwt(builder -> builder.claim("tenant_id", tenantId.toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"issuanceBasis":"UNDERWRITING_OVERRIDE","underwritingCaseId":"%s","policyholderPartyId":"%s","productVersionId":"%s",
                     "sumAssured":{"amount":"1000000.00","currencyCode":"TZS"},
                     "premiumAmount":{"amount":"15000.00","currencyCode":"TZS"},"premiumFrequency":"MONTHLY",
                     "agentOfRecordId":"%s","reasonForManualIssue":"Billing contract test issuance"}
                    """.formatted(caseId, applicantId, productVersionId, agent.agentId())))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String policyNumber = JsonPath.read(policyResponse, "$.policyNumber");

        return new Fixture(tenantId, policyNumber, applicantId, agent.agentId(), agentParty.partyId());
    }

    /** On cover, as its first premium would put it: a proposed policy's premium is paid, not waived (2026-11-08). */
    private Fixture onCover(Fixture fixture) {
        TenantContext.set(fixture.tenantId());
        try {
            policyApi.activateOnFirstPremium(fixture.policyNumber());
        } finally {
            TenantContext.clear();
        }
        return fixture;
    }

/**
     * A staff member holding a role, but not the permission this endpoint needs (2026-10-26). A bare staff token
     * names no role and so, in the tests' token mode, holds every permission -- it cannot show a refusal any more.
     */
    private static RequestPostProcessor staffWithoutPermission(UUID tenantId) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_STAFF"), new SimpleGrantedAuthority("ROLE_UNDERWRITER"))
            .jwt(builder -> builder.claim("tenant_id", tenantId.toString()));
    }

    private static RequestPostProcessor staffOf(UUID tenantId) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_STAFF"))
            .jwt(builder -> builder.claim("tenant_id", tenantId.toString()));
    }

    private static RequestPostProcessor agentOf(UUID tenantId) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_AGENTS"))
            .jwt(builder -> builder.claim("tenant_id", tenantId.toString()));
    }

    /** The policy's own agent of record, signed in: their party on the token, as the agents realm issues it. */
    private static RequestPostProcessor agentOf(Fixture fixture) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_AGENTS"))
            .jwt(builder -> builder.claim("tenant_id", fixture.tenantId().toString())
                .claim("party_id", fixture.agentPartyId().toString()));
    }

    private static RequestPostProcessor customerOf(UUID tenantId, UUID partyId) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_CUSTOMERS"))
            .jwt(builder -> builder.claim("tenant_id", tenantId.toString()).claim("party_id", partyId.toString()));
    }

    // --- GET /arrears (the collections queue) ------------------------------------------------

    /** Staff AND finance, matching the gate the chart of accounts and GL postings already use. */
    private static RequestPostProcessor financeOf(UUID tenantId) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_STAFF"),
                                  new SimpleGrantedAuthority("ROLE_FINANCE_OFFICER"))
            .jwt(builder -> builder.claim("tenant_id", tenantId.toString()));
    }

    /**
     * Opens an arrears case directly, exactly as {@code billing.sweep_billing_state()} would.
     *
     * <p>Seeded rather than driven through the sweep because the sweep is SQL on a timer and is
     * proven separately by {@code BillingSweepPsqlTest}; this class is testing the READ contract.
     */
    private void openArrearsCase(UUID tenantId, UUID invoiceId, String policyNumber,
                                   int dunningLevel, int lastNotified) throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement insert = connection.prepareStatement(
                 "INSERT INTO billing.arrears_case (tenant_id, invoice_id, policy_number, dunning_level, "
                 + "last_notified_dunning_level) VALUES (?, ?, ?, ?, ?)")) {
            insert.setObject(1, tenantId);
            insert.setObject(2, invoiceId);
            insert.setString(3, policyNumber);
            insert.setInt(4, dunningLevel);
            insert.setInt(5, lastNotified);
            assertThat(insert.executeUpdate()).isEqualTo(1);
        }
    }

    @Test
    void theArrearsQueueMatchesTheSpecAndCarriesTheMoneyOwed() throws Exception {
        Fixture fixture = issuePolicy("BILLING-ARREARS-01");
        UUID invoiceId = UUID.fromString(JsonPath.read(
            mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices").with(staffOf(fixture.tenantId())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(),
            "$[0].invoiceId"));

        openArrearsCase(fixture.tenantId(), invoiceId, fixture.policyNumber(), 3, 3);

        mockMvc.perform(get("/arrears").with(financeOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].policyNumber").value(fixture.policyNumber()))
            .andExpect(jsonPath("$.items[0].dunningLevel").value(3))
            .andExpect(jsonPath("$.items[0].lastNotifiedDunningLevel").value(3))
            // The money the case is about, resolved from the invoice. A queue without it is not
            // one anybody can work -- the first question in collections is how much.
            .andExpect(jsonPath("$.items[0].amount.amount").exists())
            .andExpect(jsonPath("$.items[0].amount.currencyCode").value("TZS"))
            .andExpect(jsonPath("$.items[0].dueDate").exists())
            .andExpect(jsonPath("$.page.totalElements").value(1));
    }

    /**
     * {@code minDunningLevel} is a FLOOR, and this is the assertion that proves it.
     *
     * <p>An exact-match filter would pass a test that only looked for the level asked about;
     * what must hold is that a WORSE case is still included (level 5 shows under a level-3
     * filter) and a better one is excluded. Hiding the level-5 cases from somebody triaging
     * level 3 upward is the failure mode.
     */
    @Test
    void theArrearsQueueFiltersByAFloorNotAnExactLevel() throws Exception {
        Fixture fixture = issuePolicy("BILLING-ARREARS-02");
        String body = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        UUID mild = UUID.fromString(JsonPath.read(body, "$[0].invoiceId"));
        UUID severe = UUID.fromString(JsonPath.read(body, "$[1].invoiceId"));

        openArrearsCase(fixture.tenantId(), mild, fixture.policyNumber(), 2, 0);
        openArrearsCase(fixture.tenantId(), severe, fixture.policyNumber(), 5, 0);

        mockMvc.perform(get("/arrears").queryParam("minDunningLevel", "3").with(financeOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            // The severe one is IN -- that is the floor behaving as a floor.
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].dunningLevel").value(5))
            .andExpect(jsonPath("$.page.totalElements").value(1));

        // And the mild one is reachable without the filter, so its absence above was the
        // filter working rather than the row never existing.
        mockMvc.perform(get("/arrears").with(financeOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.page.totalElements").value(2))
            // Worst first: the work order, not insertion order.
            .andExpect(jsonPath("$.items[0].dunningLevel").value(5));
    }

    /**
     * The queue is one tenant's work. A collections officer must never see another insurer's
     * debtors, and this endpoint is the module's only tenant-wide read -- the one place where a
     * missing tenant scope would be a cross-tenant disclosure rather than a 404.
     */
    @Test
    void theArrearsQueueNeverShowsAnotherTenantsDebtors() throws Exception {
        Fixture fixture = issuePolicy("BILLING-ARREARS-03");
        UUID invoiceId = UUID.fromString(JsonPath.read(
            mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices").with(staffOf(fixture.tenantId())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(),
            "$[0].invoiceId"));
        openArrearsCase(fixture.tenantId(), invoiceId, fixture.policyNumber(), 4, 0);

        // Same request, a different tenant's token. RLS plus the query's own tenant predicate.
        mockMvc.perform(get("/arrears").with(financeOf(UUID.randomUUID())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(0))
            .andExpect(jsonPath("$.page.totalElements").value(0));
    }

    /**
     * Finance-gated, not merely staff-gated. A per-policy invoice list is something a customer
     * may see about their own contract; a tenant-wide list of who is behind on payments is not.
     */
    @Test
    void theArrearsQueueRefusesStaffWithoutTheFinanceRole() throws Exception {
        UUID tenantId = UUID.randomUUID();

        mockMvc.perform(get("/arrears").with(staffWithoutPermission(tenantId)))
            .andExpect(status().isForbidden());

        mockMvc.perform(get("/arrears").with(agentOf(tenantId)))
            .andExpect(status().isForbidden());
    }

    /**
     * The read carries the notification catch-up forward, which is what makes the queue honest
     * about its own {@code lastNotifiedDunningLevel} column: opening the collections screen is
     * exactly when a "reached level 4, told nobody" gap should close.
     */
    @Test
    void openingTheArrearsQueueClosesThePendingNotificationGap() throws Exception {
        Fixture fixture = issuePolicy("BILLING-ARREARS-04");
        UUID invoiceId = UUID.fromString(JsonPath.read(
            mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices").with(staffOf(fixture.tenantId())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(),
            "$[0].invoiceId"));

        // Level 4 reached, nothing announced -- the state the SQL sweep leaves behind.
        openArrearsCase(fixture.tenantId(), invoiceId, fixture.policyNumber(), 4, 0);

        mockMvc.perform(get("/arrears").with(financeOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].dunningLevel").value(4))
            // Closed by the sweep this read runs. Asserting 4 rather than 0 is the whole point:
            // before the sweep was wired to anything, this stayed 0 forever.
            .andExpect(jsonPath("$.items[0].lastNotifiedDunningLevel").value(4));
    }

    // --- GET /field-receipts (the reconciliation queue) ---------------------------------------

    /** Captures a receipt the way the agent field app does, and returns its id. */
    private UUID captureReceipt(Fixture fixture, String policyNumber, String amount) throws Exception {
        String body = mockMvc.perform(post("/agents/" + fixture.agentId() + "/field-receipts")
                .with(agentOf(fixture))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"policyNumber\":\"" + policyNumber + "\",\"amount\":{\"amount\":\"" + amount
                    + "\",\"currencyCode\":\"TZS\"},\"clientIdempotencyKey\":\"" + UUID.randomUUID()
                    + "\",\"capturedAt\":\"" + Instant.now().toString() + "\"}"))
            // 202, not 201: an offline capture is ACCEPTED for reconciliation, not created as a
            // confirmed payment. The receipt exists; whether the money does is what the queue
            // this test is about is for.
            .andExpect(status().isAccepted())
            .andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.receiptId"));
    }

    /**
     * The queue exists, matches the spec, and shows the money.
     *
     * <p>Until this endpoint there was no way to read a field receipt at all: capture was the
     * entity's only endpoint, so cash an agent recorded could sit unmatched past its SLA and
     * raise a medium-severity Prometheus alert while remaining invisible to every human.
     */
    @Test
    void theReconciliationQueueMatchesTheSpecAndShowsUnmatchedCash() throws Exception {
        Fixture fixture = issuePolicy("BILLING-RECEIPTS-01");
        UUID receiptId = captureReceipt(fixture, fixture.policyNumber(), "27500.00");

        mockMvc.perform(get("/field-receipts").with(financeOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].receiptId").value(receiptId.toString()))
            .andExpect(jsonPath("$.items[0].policyNumber").value(fixture.policyNumber()))
            .andExpect(jsonPath("$.items[0].status").value("PENDING_RECONCILIATION"))
            .andExpect(jsonPath("$.items[0].amount.amount").value("27500.00"))
            .andExpect(jsonPath("$.items[0].amount.currencyCode").value("TZS"))
            // Both timestamps: the gap between them separates "we were slow" from "the field
            // was offline", and the SLA runs from the server one.
            .andExpect(jsonPath("$.items[0].capturedAtClient").exists())
            .andExpect(jsonPath("$.items[0].capturedAtServer").exists())
            // Not yet matched to a payment, and said as a null rather than as a date.
            .andExpect(jsonPath("$.items[0].reconciledAt").doesNotExist())
            // The field app's dedup token is not a fact about the money and is not exposed.
            .andExpect(jsonPath("$.items[0].clientIdempotencyKey").doesNotExist())
            .andExpect(jsonPath("$.page.totalElements").value(1));
    }

    /**
     * The agent's side (2026-11-10, the user: agents collect cash and must see what they still hold). The agent lists
     * their open collections, says they paid them in under a slip reference, and finance sees that reference on the
     * queue -- with the policyholder named, which the queue never did. Still open: it is the agent's word.
     */
    @Test
    void anAgentSeesTheCashTheyHoldAndSaysWhereTheyPaidItIn() throws Exception {
        Fixture fixture = issuePolicy("BILLING-RECEIPTS-BANKED");
        UUID receiptId = captureReceipt(fixture, fixture.policyNumber(), "15000.00");

        mockMvc.perform(get("/agents/{a}/field-receipts", fixture.agentId()).with(agentOf(fixture)))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].receiptId").value(receiptId.toString()))
            .andExpect(jsonPath("$[0].policyholderPartyId").value(fixture.policyholderPartyId().toString()))
            .andExpect(jsonPath("$[0].bankedReference").doesNotExist());

        mockMvc.perform(post("/agents/{a}/field-receipts/banked", fixture.agentId()).with(agentOf(fixture))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"receiptIds\":[\"" + receiptId + "\"],\"reference\":\" CRDB-SLIP-4471 \"}"))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$[0].bankedReference").value("CRDB-SLIP-4471"))
            .andExpect(jsonPath("$[0].bankedAt").exists())
            .andExpect(jsonPath("$[0].status").value("PENDING_RECONCILIATION"));

        mockMvc.perform(get("/field-receipts").with(financeOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].bankedReference").value("CRDB-SLIP-4471"))
            .andExpect(jsonPath("$.items[0].policyholderPartyId").value(fixture.policyholderPartyId().toString()));

        // Another agent's id in the path is refused: an agent vouches only for their own cash.
        mockMvc.perform(get("/agents/{a}/field-receipts", UUID.randomUUID()).with(agentOf(fixture)))
            .andExpect(status().isForbidden());
        // A reference is required.
        mockMvc.perform(post("/agents/{a}/field-receipts/banked", fixture.agentId()).with(agentOf(fixture))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"receiptIds\":[\"" + receiptId + "\"],\"reference\":\"\"}"))
            .andExpect(status().isBadRequest());
    }

    /**
     * The status filter, and the query the ALERT actually needs answered.
     *
     * <p>{@code FieldReceiptReconciliationOverdue} fires on a count of receipts in exactly one
     * state. This asserts that state can be asked for, and — the falsifiable half — that a
     * healthy receipt is excluded from it. A filter that was silently dropped would return the
     * overdue receipt too and pass any check that only looked for what should be there.
     */
    @Test
    void theReconciliationQueueCanAnswerTheOverdueAlertsOwnQuestion() throws Exception {
        Fixture fixture = issuePolicy("BILLING-RECEIPTS-02");
        UUID healthy = captureReceipt(fixture, fixture.policyNumber(), "1000.00");
        UUID overdue = captureReceipt(fixture, fixture.policyNumber(), "2000.00");

        // Flipped directly, exactly as billing.sweep_billing_state() would on an SLA breach --
        // the SQL half is proven separately by BillingSweepPsqlTest.
        try (Connection connection = dataSource.getConnection();
             PreparedStatement update = connection.prepareStatement(
                 "UPDATE billing.field_receipt SET status = 'RECONCILIATION_OVERDUE' WHERE receipt_id = ?")) {
            update.setObject(1, overdue);
            assertThat(update.executeUpdate()).isEqualTo(1);
        }

        mockMvc.perform(get("/field-receipts")
                .queryParam("status", "RECONCILIATION_OVERDUE")
                .with(financeOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].receiptId").value(overdue.toString()))
            .andExpect(jsonPath("$.page.totalElements").value(1));

        // The healthy one is reachable unfiltered, so its absence above was the filter working
        // rather than the row never existing.
        mockMvc.perform(get("/field-receipts").with(financeOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.page.totalElements").value(2));

        mockMvc.perform(get("/field-receipts")
                .queryParam("status", "PENDING_RECONCILIATION")
                .with(financeOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].receiptId").value(healthy.toString()));
    }

    /**
     * Unreconciled cash is one tenant's problem. This and the arrears queue are the module's
     * only tenant-wide reads, so they are the two places a missing tenant scope would be a
     * cross-tenant disclosure of money rather than a 404.
     */
    @Test
    void theReconciliationQueueNeverShowsAnotherTenantsCash() throws Exception {
        Fixture fixture = issuePolicy("BILLING-RECEIPTS-03");
        captureReceipt(fixture, fixture.policyNumber(), "9000.00");

        mockMvc.perform(get("/field-receipts").with(financeOf(UUID.randomUUID())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(0))
            .andExpect(jsonPath("$.page.totalElements").value(0));
    }

    /**
     * Finance-gated. An agent may CAPTURE a receipt (that endpoint is agents-only); a
     * tenant-wide view of everyone's unreconciled cash is a different question with a different
     * audience, and the agent who captured one is not entitled to the whole book.
     */
    @Test
    void theReconciliationQueueRefusesAgentsAndUngatedStaff() throws Exception {
        UUID tenantId = UUID.randomUUID();

        mockMvc.perform(get("/field-receipts").with(agentOf(tenantId)))
            .andExpect(status().isForbidden());

        mockMvc.perform(get("/field-receipts").with(staffWithoutPermission(tenantId)))
            .andExpect(status().isForbidden());
    }

    // --- GET /policies/{policyNumber}/invoices -----------------------------------------------

    @Test
    void listInvoicesMatchesOpenApiContractWithRealInvoices() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-LIST-01");

        mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            // openApi().isValid() does NOT check primitive JSON types (measured: a type:string field
            // emitted as a number reports hasErrors=false). Named schema is the ELEMENT type here,
            // since this response is a bare JSON array -- every one of the 12 invoices is checked,
            // covering amount.amount (decimal string) and the nullable integer dunningLevel.
            .andExpect(SpecTypeConformance.matchesDeclaredTypes(SPEC_PATH, "InvoiceView"))
            // 12-month schedule horizon / MONTHLY frequency, same math as
            // BillingApiIntegrationTest.issuingAPolicyGeneratesAnActiveScheduleAndInvoicesAhead.
            .andExpect(jsonPath("$.length()").value(12))
            .andExpect(jsonPath("$[0].policyNumber").value(fixture.policyNumber()))
            .andExpect(jsonPath("$[0].amount.amount").value("15000.00"))
            .andExpect(jsonPath("$[0].amount.currencyCode").value("TZS"))
            .andExpect(jsonPath("$[0].status").value("DUE"))
            // Nothing paid or credited yet, so everything charged is owed.
            .andExpect(jsonPath("$[0].amountPaid.amount").value("0.00"))
            .andExpect(jsonPath("$[0].amountCredited.amount").value("0.00"))
            .andExpect(jsonPath("$[0].balanceDue.amount").value("15000.00"))
            // A scheduled premium, not raised by a monthly file.
            .andExpect(jsonPath("$[0].enrolmentSubmissionId").doesNotExist());
    }

    @Autowired private tz.co.nlolo.lifeplatform.billing.application.BillingApiImpl billingApiImpl;

    /** Money movement step 5: the balance and its statement, as the Billing tab reads them. */
    @Test
    void theBalanceAndItsStatementMatchTheSpec() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-BALANCE-01");
        mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/balance").with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.balance.amount").value("0.00"))
            .andExpect(jsonPath("$.coversPremiumsTo").value(org.hamcrest.Matchers.nullValue()));

        String invoices = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andReturn().getResponse().getContentAsString();
        UUID invoiceId = UUID.fromString(JsonPath.read(invoices, "$[0].invoiceId"));
        TenantContext.set(fixture.tenantId());
        try {
            billingApiImpl.applyConfirmedPayment(invoiceId, new java.math.BigDecimal("20000.00"), "TZS", "SLIP-CT-BAL",
                "Amina", "CASH", UUID.randomUUID());
        } finally {
            TenantContext.clear();
        }

        mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/balance").with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.balance.amount").value("5000.00"));
        mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/balance/statement").with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.total").value(2))
            .andExpect(jsonPath("$.lines[0].type").value("PREMIUM_PAID"))
            .andExpect(jsonPath("$.lines[0].amount.amount").value("-15000.00"))
            .andExpect(jsonPath("$.lines[0].balanceAfter.amount").value("5000.00"))
            .andExpect(jsonPath("$.lines[1].type").value("DEPOSIT"));
        mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/balance/statement?size=0")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isBadRequest());
    }

    /** A credit is readable, and the invoice it is credited against says so in its balance --
     * the two halves the policy page needs to show what is actually owed. */
    @Test
    void creditsAreListedAndReduceTheInvoiceBalance() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-CREDIT-01");
        String invoices = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andReturn().getResponse().getContentAsString();
        String invoiceId = com.jayway.jsonpath.JsonPath.read(invoices, "$[0].invoiceId");
        try (java.sql.Connection connection = dataSource.getConnection();
             java.sql.PreparedStatement insert = connection.prepareStatement(
                 "INSERT INTO billing.premium_credit (tenant_id, policy_number, policy_member_id, "
                     + "original_invoice_id, amount, currency, exit_reason, exit_date) "
                     + "VALUES (?, ?, ?, ?, 4200.00, 'TZS', 'SETTLED_EARLY', DATE '2026-09-24')")) {
            insert.setObject(1, fixture.tenantId());
            insert.setString(2, fixture.policyNumber());
            insert.setObject(3, UUID.randomUUID());
            insert.setObject(4, UUID.fromString(invoiceId));
            insert.executeUpdate();
        }

        mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/credits")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(SpecTypeConformance.matchesDeclaredTypes(SPEC_PATH, "PremiumCreditView"))
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].originalInvoiceId").value(invoiceId))
            .andExpect(jsonPath("$[0].amount.amount").value("4200.00"))
            .andExpect(jsonPath("$[0].exitReason").value("SETTLED_EARLY"));

        mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$[0].amount.amount").value("15000.00"))
            .andExpect(jsonPath("$[0].amountCredited.amount").value("4200.00"))
            .andExpect(jsonPath("$[0].balanceDue.amount").value("10800.00"));
    }

    @Test
    void listInvoicesRejectsWrongCustomerWith403() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-LIST-02");
        UUID stranger = UUID.randomUUID();

        mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(customerOf(fixture.tenantId(), stranger)))
            .andExpect(status().isForbidden())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
    }

    @Test
    void listInvoicesForNonexistentPolicyReturnsNotFoundNotServerError() throws Exception {
        mockMvc.perform(get("/policies/NOSUCHPOLICY1/invoices")
                .with(staffOf(UUID.randomUUID())))
            .andExpect(status().isNotFound())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.errorCode").value("POLICY_NOT_FOUND"));
    }

    // --- GET /policies/{policyNumber}/invoices/next-due --------------------------------------

    @Test
    void getNextDueInvoiceMatchesOpenApiContract() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-NEXTDUE-01");

        mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices/next-due")
                .with(agentOf(fixture)))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.policyNumber").value(fixture.policyNumber()))
            .andExpect(jsonPath("$.status").value("DUE"));
    }

    @Test
    void getNextDueInvoiceReturns404WhenEveryInvoiceHasBeenWaived() throws Exception {
        Fixture fixture = onCover(issuePolicy("BILLING-CONTRACT-NEXTDUE-02"));

        String listResponse = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<String> invoiceIds = JsonPath.read(listResponse, "$[*].invoiceId");
        assertThat(invoiceIds).isNotEmpty();
        for (String invoiceId : invoiceIds) {
            mockMvc.perform(post("/invoices/" + invoiceId + "/waiver")
                    .with(financeOf(fixture.tenantId()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"reason":"Contract test bulk waiver"}
                        """))
                .andExpect(status().isOk());
        }

        mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices/next-due")
                .with(agentOf(fixture)))
            .andExpect(status().isNotFound())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.errorCode").value("INVOICE_NOT_FOUND"));
    }

    // --- POST /invoices/{invoiceId}/waiver ---------------------------------------------------

    @Test
    void waiveInvoiceMatchesOpenApiContract() throws Exception {
        Fixture fixture = onCover(issuePolicy("BILLING-CONTRACT-WAIVER-01"));
        String listResponse = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String invoiceId = JsonPath.read(listResponse, "$[0].invoiceId");

        mockMvc.perform(post("/invoices/" + invoiceId + "/waiver")
                .with(financeOf(fixture.tenantId()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"reason":"Contract test waiver reason"}
                    """))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH));

        mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].status").value("WAIVED"));

        // A second waiver is refused (2026-11-08); undoing the first owes the premium again.
        mockMvc.perform(post("/invoices/" + invoiceId + "/waiver")
                .with(financeOf(fixture.tenantId()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"reason":"Contract test second waiver"}
                    """))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("WAIVER_REFUSED"));
        mockMvc.perform(post("/invoices/" + invoiceId + "/waiver/undo")
                .with(financeOf(fixture.tenantId()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"reason":"Contract test: waived in error"}
                    """))
            .andExpect(status().isOk())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH));
        mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].status").value("DUE"));
    }

    @Test
    void waiveInvoiceRejectsNonStaffWith403() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-WAIVER-02");
        String listResponse = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String invoiceId = JsonPath.read(listResponse, "$[0].invoiceId");

        mockMvc.perform(post("/invoices/" + invoiceId + "/waiver")
                .with(agentOf(fixture))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"reason":"Contract test waiver reason"}
                    """))
            .andExpect(status().isForbidden())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
    }

    @Test
    void waiveInvoiceForNonexistentInvoiceReturnsNotFoundNotServerError() throws Exception {
        mockMvc.perform(post("/invoices/" + UUID.randomUUID() + "/waiver")
                .with(financeOf(UUID.randomUUID()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"reason":"Contract test waiver reason"}
                    """))
            .andExpect(status().isNotFound())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.errorCode").value("INVOICE_NOT_FOUND"));
    }

    @Test
    void waiveInvoiceRejectsAShortReasonWith400() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-WAIVER-03");
        String listResponse = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String invoiceId = JsonPath.read(listResponse, "$[0].invoiceId");

        // No openApi().isValid(SPEC_PATH) here -- the request body ITSELF violates the schema
        // (reason under minLength 10), so strict request-side validation would fail before the
        // response is even considered. Same reason PolicyLoanContractTest punts 400-body-shape
        // coverage to its own dedicated *ValidationContractTest classes rather than this matcher.
        mockMvc.perform(post("/invoices/" + invoiceId + "/waiver")
                .with(financeOf(fixture.tenantId()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"reason":"short"}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    // --- POST /invoices/{invoiceId}/payment-request (M5, Task 7) ----------------------------

    @Test
    void requestPaymentForInvoiceMatchesOpenApiContractForAStaffToken() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-PAYREQ-01");
        String listResponse = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String invoiceId = JsonPath.read(listResponse, "$[0].invoiceId");

        mockMvc.perform(post("/invoices/" + invoiceId + "/payment-request")
                .with(staffOf(fixture.tenantId()))
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "contract-payreq-01-attempt-1")
                .content("""
                    {"payerRef":"0712345678"}
                    """))
            .andExpect(status().isAccepted())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH));
    }

    /** @PreAuthorize on requestPaymentForInvoice allows REALM_STAFF or REALM_AGENTS -- unlike
     * waiveInvoice (staff-only), this endpoint has two admitted roles, so this test proves the
     * agent branch specifically, not just that staff (already proven above) also works. */
    @Test
    void requestPaymentForInvoiceAlsoAcceptsAnAgentToken() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-PAYREQ-02");
        String listResponse = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String invoiceId = JsonPath.read(listResponse, "$[0].invoiceId");

        mockMvc.perform(post("/invoices/" + invoiceId + "/payment-request")
                .with(agentOf(fixture))
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "contract-payreq-02-attempt-1")
                .content("""
                    {"payerRef":"0712345679"}
                    """))
            .andExpect(status().isAccepted())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH));
    }

    @Test
    void requestPaymentForInvoiceRejectsANonOwningCustomerWith403() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-PAYREQ-03");
        String listResponse = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String invoiceId = JsonPath.read(listResponse, "$[0].invoiceId");

        // M12 Task 2: @PreAuthorize on requestPaymentForInvoice now also admits REALM_CUSTOMERS,
        // gated on object-level ownership (enforceCustomerOwnPolicyOnly). A stranger customer --
        // not the policy's own policyholderPartyId -- is still rejected with 403; the policy
        // owner's own-invoice acceptance path is covered by
        // BillingCustomerPaymentTest.customerCannotRequestPaymentForAnotherPartysInvoice.
        mockMvc.perform(post("/invoices/" + invoiceId + "/payment-request")
                .with(customerOf(fixture.tenantId(), UUID.randomUUID()))
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "contract-payreq-03-attempt-1")
                .content("""
                    {"payerRef":"0712345680"}
                    """))
            .andExpect(status().isForbidden())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
    }

    @Test
    void requestPaymentForInvoiceForNonexistentInvoiceReturnsNotFoundNotServerError() throws Exception {
        mockMvc.perform(post("/invoices/" + UUID.randomUUID() + "/payment-request")
                .with(staffOf(UUID.randomUUID()))
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "contract-payreq-04-attempt-1")
                .content("""
                    {"payerRef":"0712345681"}
                    """))
            .andExpect(status().isNotFound())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.errorCode").value("INVOICE_NOT_FOUND"));
    }

    @Test
    void requestPaymentForInvoiceRejectsABlankPayerRefWith400() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-PAYREQ-04");
        String listResponse = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String invoiceId = JsonPath.read(listResponse, "$[0].invoiceId");

        // No openApi().isValid(SPEC_PATH) here, same reason as waiveInvoiceRejectsAShortReasonWith400
        // -- PaymentRequestDto's real @NotBlank on payerRef is what rejects this, not the OpenAPI
        // schema (which places no minLength on payerRef), so this proves the Java-side validation
        // annotation is genuinely wired, not merely declared.
        mockMvc.perform(post("/invoices/" + invoiceId + "/payment-request")
                .with(staffOf(fixture.tenantId()))
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "contract-payreq-05-attempt-1")
                .content("""
                    {"payerRef":""}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    /** 2026-12-19 savings review: "200" was taken as a phone and the request sat waiting. */
    @Test
    void requestPaymentForInvoiceRefusesAPayerThatIsNotAPhoneNumber() throws Exception {
        Fixture fixture = issuePolicy("BILLING-PAYREQ-PHONE");
        String listResponse = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String invoiceId = JsonPath.read(listResponse, "$[0].invoiceId");
        mockMvc.perform(post("/invoices/" + invoiceId + "/payment-request")
                .with(staffOf(fixture.tenantId()))
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "contract-payreq-badphone-1")
                .content("""
                    {"payerRef":"200"}
                    """))
            .andExpect(status().isBadRequest());
    }

    /**
     * Review fix (I1). The {@code Idempotency-Key} header is REQUIRED on this endpoint and must be
     * rejected with 400 rather than defaulted to anything, because every candidate default
     * reintroduces a real bug: defaulting to the invoice id is the original single-shot-forever bug
     * (payment claims {@code (tenant_id, key)} once and drops every later attempt, so an operator
     * retry after an {@code INSUFFICIENT_FUNDS} decline reaches the rail zero times while this
     * endpoint still answers 202), and defaulting to a fresh random value silently discards
     * duplicate-submission protection for a double-clicking operator.
     *
     * <p>Asserts the openApi validity of the 400 as well as its status, since openapi-billing.yaml
     * now declares the header {@code required: true} -- so the spec and the implementation are
     * pinned to each other in both directions rather than only the happy path.
     */
    @Test
    void requestPaymentForInvoiceWithoutAnIdempotencyKeyHeaderIsRejectedWith400() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-PAYREQ-06");
        String listResponse = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String invoiceId = JsonPath.read(listResponse, "$[0].invoiceId");

        // No Idempotency-Key header at all.
        mockMvc.perform(post("/invoices/" + invoiceId + "/payment-request")
                .with(staffOf(fixture.tenantId()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"payerRef":"0712345682"}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));

        // Present but blank is the same rejection, via the same single code path -- a header that
        // exists with an empty value must not slip through a presence-only check.
        mockMvc.perform(post("/invoices/" + invoiceId + "/payment-request")
                .with(staffOf(fixture.tenantId()))
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "   ")
                .content("""
                    {"payerRef":"0712345682"}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    /**
     * Review fix (I1), the other half: a RETRY with a NEW key is accepted. Before the fix this was
     * impossible at the domain level -- the first attempt permanently consumed the invoice's only
     * key -- and impossible to express at the HTTP level, since there was no way for a client to say
     * "this is a new attempt, not a redelivery of the old one". Both requests here target the SAME
     * invoice with DIFFERENT keys and both must be accepted.
     *
     * <p>This test proves the HTTP contract admits the retry. The domain-level proof that a new key
     * actually reaches the rail a second time while a repeated key does not lives in
     * {@code BillingApiIntegrationTest.aRetryWithANewIdempotencyKeyReachesTheRailAgainWhileARepeatedKeyDoesNot},
     * which counts real gateway calls -- an HTTP 202 alone cannot distinguish those two, which is
     * precisely how the original bug went unnoticed.
     */
    @Test
    void requestPaymentForInvoiceAcceptsARetryWithADifferentIdempotencyKey() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-PAYREQ-07");
        String listResponse = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String invoiceId = JsonPath.read(listResponse, "$[0].invoiceId");

        mockMvc.perform(post("/invoices/" + invoiceId + "/payment-request")
                .with(staffOf(fixture.tenantId()))
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "contract-payreq-07-attempt-1")
                .content("""
                    {"payerRef":"0712345683"}
                    """))
            .andExpect(status().isAccepted())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH));

        // A genuine second attempt against the same invoice, distinguished only by its key.
        mockMvc.perform(post("/invoices/" + invoiceId + "/payment-request")
                .with(staffOf(fixture.tenantId()))
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "contract-payreq-07-attempt-2")
                .content("""
                    {"payerRef":"0712345683"}
                    """))
            .andExpect(status().isAccepted())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH));
    }

    // --- POST /agents/{agentId}/field-receipts -----------------------------------------------

    @Test
    void captureFieldReceiptMatchesOpenApiContractAndPersistsPendingReconciliation() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-RECEIPT-01");
        UUID agentId = fixture.agentId();
        String idempotencyKey = "contract-key-" + UUID.randomUUID();

        String response = mockMvc.perform(post("/agents/" + agentId + "/field-receipts")
                .with(agentOf(fixture))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"policyNumber":"%s","amount":{"amount":"15000.00","currencyCode":"TZS"},
                     "clientIdempotencyKey":"%s","capturedAt":"2026-08-11T10:00:00Z"}
                    """.formatted(fixture.policyNumber(), idempotencyKey)))
            .andExpect(status().isAccepted())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andExpect(jsonPath("$.status").value("PENDING_RECONCILIATION"))
            .andExpect(jsonPath("$.receiptId").exists())
            .andReturn().getResponse().getContentAsString();
        UUID receiptId = UUID.fromString(JsonPath.read(response, "$.receiptId"));

        // State change, not just status code: confirms the row genuinely landed in
        // PENDING_RECONCILIATION, not merely that the HTTP layer echoed that string back.
        TenantContext.set(fixture.tenantId());
        try {
            Optional<FieldReceipt> receipt = fieldReceiptRepository.findByTenantIdAndClientIdempotencyKey(fixture.tenantId(), idempotencyKey);
            assertThat(receipt).isPresent();
            assertThat(receipt.get().getReceiptId()).isEqualTo(receiptId);
            assertThat(receipt.get().getStatus()).isEqualTo("PENDING_RECONCILIATION");
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void captureFieldReceiptRejectsAnInvalidBodyWith400() throws Exception {
        // No openApi().isValid(SPEC_PATH) here, for the same reason as
        // waiveInvoiceRejectsAShortReasonWith400 above -- the missing policyNumber makes the
        // REQUEST itself schema-invalid, which strict validation flags before the response.
        mockMvc.perform(post("/agents/" + UUID.randomUUID() + "/field-receipts")
                .with(agentOf(UUID.randomUUID()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"amount":{"amount":"15000.00","currencyCode":"TZS"},
                     "clientIdempotencyKey":"missing-policy-number","capturedAt":"2026-08-11T10:00:00Z"}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    @Test
    void captureFieldReceiptIsIdempotentOnARepeatedClientKey() throws Exception {
        Fixture fixture = issuePolicy("BILLING-CONTRACT-RECEIPT-02");
        UUID agentId = fixture.agentId();
        String idempotencyKey = "contract-key-" + UUID.randomUUID();
        String body = """
            {"policyNumber":"%s","amount":{"amount":"15000.00","currencyCode":"TZS"},
             "clientIdempotencyKey":"%s","capturedAt":"2026-08-11T10:00:00Z"}
            """.formatted(fixture.policyNumber(), idempotencyKey);

        String firstResponse = mockMvc.perform(post("/agents/" + agentId + "/field-receipts")
                .with(agentOf(fixture))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String firstReceiptId = JsonPath.read(firstResponse, "$.receiptId");

        String secondResponse = mockMvc.perform(post("/agents/" + agentId + "/field-receipts")
                .with(agentOf(fixture))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isAccepted())
            .andExpect(OpenApiValidationMatchers.openApi().isValid(SPEC_PATH))
            .andReturn().getResponse().getContentAsString();
        String secondReceiptId = JsonPath.read(secondResponse, "$.receiptId");

        assertThat(secondReceiptId).isEqualTo(firstReceiptId);

        TenantContext.set(fixture.tenantId());
        try {
            List<FieldReceipt> all = fieldReceiptRepository.findAll().stream()
                .filter(r -> r.getClientIdempotencyKey().equals(idempotencyKey)).toList();
            assertThat(all).hasSize(1);
        } finally {
            TenantContext.clear();
        }
    }
    /**
     * Waiving is finance work, and until now it was not gated as such.
     *
     * <p>The endpoint was {@code hasRole('REALM_STAFF')}, so an underwriter or a claims assessor
     * could write off a premium — a final, silent ledger movement that publishes
     * {@code billing.InvoiceWaived} and resolves the invoice's arrears case. The existing 403
     * test above only proves an AGENT is refused, which was true of every staff endpoint and
     * therefore proved nothing about who inside the staff realm may do this.
     *
     * <p>Paired with the same call succeeding for finance, so this is a gate and not a breakage.
     */
    @Test
    void waiveInvoiceIsRefusedForAStaffMemberWhoIsNotFinance() throws Exception {
        Fixture fixture = onCover(issuePolicy("BILLING-CONTRACT-WAIVER-GATE"));
        String listResponse = mockMvc.perform(get("/policies/" + fixture.policyNumber() + "/invoices")
                .with(staffOf(fixture.tenantId())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String invoiceId = JsonPath.read(listResponse, "$[0].invoiceId");

        // A real staff identity with a real job, and not the right one.
        mockMvc.perform(post("/invoices/" + invoiceId + "/waiver")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_REALM_STAFF"),
                        new SimpleGrantedAuthority("ROLE_UNDERWRITER"))
                    .jwt(builder -> builder.claim("tenant_id", fixture.tenantId().toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"reason":"An underwriter should not be able to write this off"}
                    """))
            .andExpect(status().isForbidden());

        // The invoice is still waivable by somebody who may: the refusal above is about the
        // caller, not about the invoice having been left in a state nobody can act on.
        mockMvc.perform(post("/invoices/" + invoiceId + "/waiver")
                .with(financeOf(fixture.tenantId()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"reason":"Finance may write it off"}
                    """))
            .andExpect(status().isOk());
    }
}

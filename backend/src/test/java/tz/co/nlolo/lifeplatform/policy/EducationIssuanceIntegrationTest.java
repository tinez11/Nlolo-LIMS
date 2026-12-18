package tz.co.nlolo.lifeplatform.policy;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.benefitpayout.api.BenefitPayoutApi;
import tz.co.nlolo.lifeplatform.benefitpayout.api.PayoutInstalmentView;
import tz.co.nlolo.lifeplatform.product.api.PayoutKind;
import tz.co.nlolo.lifeplatform.funeral.FuneralTestFixtures;
import tz.co.nlolo.lifeplatform.funeral.FuneralTestMigrations;
import tz.co.nlolo.lifeplatform.party.api.Sex;
import tz.co.nlolo.lifeplatform.policy.api.PolicyApi;
import tz.co.nlolo.lifeplatform.policy.api.PolicyEducationTermsView;
import tz.co.nlolo.lifeplatform.policy.api.PolicyView;
import tz.co.nlolo.lifeplatform.product.api.EducationBasis;
import tz.co.nlolo.lifeplatform.product.api.EducationQuote;
import tz.co.nlolo.lifeplatform.product.api.EducationQuoteInput;
import tz.co.nlolo.lifeplatform.product.api.PremiumFrequency;
import tz.co.nlolo.lifeplatform.product.api.ProductApi;
import tz.co.nlolo.lifeplatform.underwriting.EducationTestFixtures;
import tz.co.nlolo.lifeplatform.underwriting.api.DecisionOutcome;
import tz.co.nlolo.lifeplatform.underwriting.api.EducationChoice;
import tz.co.nlolo.lifeplatform.underwriting.api.ProposalDetails;
import tz.co.nlolo.lifeplatform.underwriting.api.UnderwritingApi;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static tz.co.nlolo.lifeplatform.annuity.AnnuityTestFixtures.asTenant;

/**
 * Education formula cover, Step 2: an accepted education case is issued at the formula's premium for the customer's own
 * options -- never the per-mille formula -- with the underwriter's loading on top, keeps its terms (policy V46), and
 * covers only the riders the customer chose.
 */
@Testcontainers
@SpringBootTest(classes = Application.class)
@Import(FuneralTestFixtures.class)
@org.springframework.test.context.event.RecordApplicationEvents
class EducationIssuanceIntegrationTest {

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
            Stream.concat(Stream.of(FuneralTestMigrations.ALL), Stream.of(
                "db-migrations/product/V36__education_terms.sql",
                "db-migrations/underwriting/V25__education_choice.sql",
                "db-migrations/policy/V46__education_terms.sql",
                "db-migrations/policy/V47__education_event.sql",
                "db-migrations/policy/V48__education_payout_phase.sql",
                "db-migrations/policy/V49__education_commission.sql")).toArray(String[]::new));
    }

    private static final BigDecimal TARGET = new BigDecimal("100000000");

    @Autowired private FuneralTestFixtures people;
    @Autowired private ProductApi productApi;
    @Autowired private UnderwritingApi underwritingApi;
    @Autowired private PolicyApi policyApi;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private BenefitPayoutApi benefitPayoutApi;
    @Autowired private org.springframework.test.context.event.ApplicationEvents events;
    @Autowired private tz.co.nlolo.lifeplatform.benefitpayout.application.BenefitPayoutApiImpl payouts;

    private PayoutInstalmentView maturityOf(UUID tenant, String policyNumber) {
        return asTenant(tenant, () -> benefitPayoutApi.listForPolicy(policyNumber)).stream()
            .filter(i -> i.kind() == PayoutKind.MATURITY).findFirst().orElseThrow();
    }

    /** 100,000,000 over five years, monthly, no riders, paid as four yearly instalments (Step 4). */
    private static EducationChoice fourYearlyInstalments() {
        return new EducationChoice(EducationQuoteInput.Mode.TARGET, TARGET, false, false, null,
            EducationQuoteInput.Payout.INSTALMENTS, 4, tz.co.nlolo.lifeplatform.product.api.PayoutFrequency.ANNUAL);
    }

    private List<PayoutInstalmentView> sortedMaturities(UUID tenant, String policyNumber) {
        return asTenant(tenant, () -> benefitPayoutApi.listForPolicy(policyNumber)).stream()
            .filter(i -> i.kind() == PayoutKind.MATURITY)
            .sorted(java.util.Comparator.comparing(PayoutInstalmentView::dueDate)).toList();
    }

    /** Step 4: instalments -- the first on the maturity date, then every year, at the priced amount. */
    @Test
    void instalmentsAreScheduledFromTheMaturityDate() {
        UUID tenant = UUID.randomUUID();
        Sold sold = sell(tenant, DecisionOutcome.ACCEPT, null, fourYearlyInstalments());
        LocalDate matures = asTenant(tenant, () -> policyApi.getPolicy(sold.policyNumber())).maturityDate();

        List<PayoutInstalmentView> maturities = sortedMaturities(tenant, sold.policyNumber());
        assertThat(maturities).extracting(PayoutInstalmentView::dueDate)
            .containsExactly(matures, matures.plusYears(1), matures.plusYears(2), matures.plusYears(3));
        assertThat(sold.formula().instalmentCount()).isEqualTo(4);
        assertThat(maturities).allSatisfy(m -> assertThat(m.originalAmount())
            .isEqualByComparingTo(sold.formula().instalmentAmount()));
    }

    /** Step 4: the first instalment matures the policy; the next still falls due on the MATURED policy. */
    @Test
    void aLaterInstalmentFallsDueOnTheMaturedPolicy() {
        UUID tenant = UUID.randomUUID();
        Sold sold = sell(tenant, DecisionOutcome.ACCEPT, null, fourYearlyInstalments());
        asTenant(tenant, () -> { policyApi.activateOnFirstPremium(sold.policyNumber()); return null; });
        List<PayoutInstalmentView> m = sortedMaturities(tenant, sold.policyNumber());
        // The drain dates them; the test brings the first two forward (distinct days: one row per row and date).
        jdbc.update("UPDATE benefitpayout.payout_instalment SET due_date = CURRENT_DATE - 1 WHERE instalment_id = ?",
            m.get(0).instalmentId());
        jdbc.update("UPDATE benefitpayout.payout_instalment SET due_date = CURRENT_DATE WHERE instalment_id = ?",
            m.get(1).instalmentId());
        // Premiums are owed to the maturity; settle them for the test so nothing is held for arrears.
        asTenant(tenant, () -> { payouts.endPremiumsAfter(sold.policyNumber(), LocalDate.now(), true); return null; });

        asTenant(tenant, () -> { payouts.fallDue(m.get(0).instalmentId()); return null; });
        assertThat(asTenant(tenant, () -> policyApi.getPolicy(sold.policyNumber())).status())
            .isEqualTo(tz.co.nlolo.lifeplatform.policy.api.PolicyStatus.MATURED);
        asTenant(tenant, () -> { payouts.fallDue(m.get(1).instalmentId()); return null; });

        assertThat(sortedMaturities(tenant, sold.policyNumber()).get(1).status())
            .isEqualTo(tz.co.nlolo.lifeplatform.benefitpayout.api.InstalmentStatus.DUE);
    }

    /**
     * Step 4: maturing says the plan is still in payment; a death recorded in the instalment years sends what is unpaid
     * to the beneficiary; each instalment paid counts down, and a death before maturity is refused (it is a claim).
     */
    @Test
    void theInstalmentYearsAreInPaymentCountDownAndADeathSendsTheRestToTheBeneficiary() {
        UUID tenant = UUID.randomUUID();
        Sold sold = sell(tenant, DecisionOutcome.ACCEPT, null, fourYearlyInstalments());
        asTenant(tenant, () -> { policyApi.activateOnFirstPremium(sold.policyNumber()); return null; });
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> asTenant(tenant, () ->
                policyApi.recordEducationParentDeath(sold.policyNumber(), LocalDate.now(), "staff")))
            .hasMessageContaining("a death before maturity is a death claim");

        List<PayoutInstalmentView> m = sortedMaturities(tenant, sold.policyNumber());
        jdbc.update("UPDATE benefitpayout.payout_instalment SET due_date = CURRENT_DATE WHERE instalment_id = ?",
            m.get(0).instalmentId());
        asTenant(tenant, () -> { payouts.endPremiumsAfter(sold.policyNumber(), LocalDate.now(), true); return null; });
        asTenant(tenant, () -> { payouts.fallDue(m.get(0).instalmentId()); return null; });

        // Matured -- and the event says it is in payment, with four instalments of the priced amount still owed.
        assertThat(events.stream(tz.co.nlolo.lifeplatform.DomainEventEnvelope.class)
                .filter(e -> e.eventType().equals("policy.PolicyMatured")))
            .singleElement()
            .satisfies(e -> {
                @SuppressWarnings("unchecked")
                Map<String, Object> payload = (Map<String, Object>) e.payload();
                assertThat(payload).containsEntry("inPayment", true).containsEntry("payoutsRemaining", 4)
                    .containsEntry("instalmentFrequency", "ANNUAL");
            });

        // The first is paid: three are left, and the policy knows it.
        asTenant(tenant, () -> {
            payouts.review(m.get(0).instalmentId(), "0712000222", null, null, "reviewer-a");
            payouts.approve(m.get(0).instalmentId(), "approver-b");
            payouts.markPaid(m.get(0).instalmentId(), UUID.randomUUID(), null);
            return null;
        });
        assertThat(asTenant(tenant, () -> policyApi.educationTerms(sold.policyNumber())).orElseThrow().payoutsRemaining())
            .isEqualTo(3);
        assertThat(events.stream(tz.co.nlolo.lifeplatform.DomainEventEnvelope.class)
                .filter(e -> e.eventType().equals("policy.EducationInstalmentPaid")))
            .singleElement()
            .satisfies(e -> assertThat(((Map<?, ?>) e.payload()).get("remaining")).isEqualTo(3));

        // The parent dies in the instalment years: the three unpaid go to the beneficiary; the paid one stays as it was.
        LocalDate died = LocalDate.now().minusDays(1);
        assertThat(asTenant(tenant, () -> policyApi.recordEducationParentDeath(sold.policyNumber(), died, "staff"))
            .parentDiedOn()).isEqualTo(died);
        List<PayoutInstalmentView> after = sortedMaturities(tenant, sold.policyNumber());
        assertThat(after.get(0).paysBeneficiary()).isFalse();
        assertThat(after.subList(1, 4)).allSatisfy(r -> assertThat(r.paysBeneficiary()).isTrue());
    }

    /** Step 3: a death on an education plan cancels nothing it still owes -- the maturity stays, for the beneficiary. */
    @Test
    void aDeathKeepsTheMaturityForTheBeneficiary() {
        UUID tenant = UUID.randomUUID();
        Sold sold = sell(tenant, DecisionOutcome.ACCEPT, null);
        asTenant(tenant, () -> { payouts.onDeathClaimApproved(sold.policyNumber(), LocalDate.now()); return null; });

        PayoutInstalmentView maturity = maturityOf(tenant, sold.policyNumber());
        assertThat(maturity.status()).isNotEqualTo(tz.co.nlolo.lifeplatform.benefitpayout.api.InstalmentStatus.CANCELLED);
        assertThat(maturity.paysBeneficiary()).isTrue();
        assertThat(maturity.proofOfLifeRequired()).isFalse();
        assertThat(maturity.originalAmount()).isEqualByComparingTo(TARGET);
    }

    /**
     * Step 3: once the claim is paid, the payout tally owes no premium -- neither after the event nor the waived ones
     * before it -- so the maturity is never held for money nobody owes.
     */
    @Test
    void thePaidClaimLeavesNoPremiumForTheMaturityToWaitOn() {
        UUID tenant = UUID.randomUUID();
        Sold sold = sell(tenant, DecisionOutcome.ACCEPT, null);
        asTenant(tenant, () -> { policyApi.activateOnFirstPremium(sold.policyNumber()); return null; });
        UUID claimId = UUID.randomUUID();
        LocalDate died = LocalDate.now();
        asTenant(tenant, () -> { policyApi.dischargeForSettledClaim(sold.policyNumber(), null, null, died, claimId,
            "claims:" + claimId); return null; });

        // benefitpayout heard policy.PremiumsEnded (waiveArrears): the paying end is the event, and it counts as paid.
        Map<String, Object> tally = jdbc.queryForMap(
            "SELECT premium_paying_until, paid_to_date FROM benefitpayout.premium_tally WHERE policy_number = ?",
            sold.policyNumber());
        assertThat(((java.sql.Date) tally.get("premium_paying_until")).toLocalDate()).isEqualTo(died);
        assertThat(((java.sql.Date) tally.get("paid_to_date")).toLocalDate()).isEqualTo(died);
        assertThat(maturityOf(tenant, sold.policyNumber()).status())
            .isNotEqualTo(tz.co.nlolo.lifeplatform.benefitpayout.api.InstalmentStatus.CANCELLED);
    }

    /**
     * Step 3: the first settled event claim pays, premiums stop -- unpaid ones from before the event waived (user,
     * 2026-12-17) -- the plan runs on, the paid claim still reads its own cover, and a second event is refused.
     */
    @Test
    void theFirstClaimLeavesThePlanInForceWaivesWhatIsOwedAndIsTheOnlyOne() {
        UUID tenant = UUID.randomUUID();
        Sold sold = sell(tenant, DecisionOutcome.ACCEPT, null);       // death + critical illness, lump sum
        asTenant(tenant, () -> { policyApi.activateOnFirstPremium(sold.policyNumber()); return null; });
        long unpaidBefore = jdbc.queryForObject("SELECT count(*) FROM billing.premium_invoice WHERE policy_number = ?"
            + " AND status IN ('DUE','IN_GRACE','OVERDUE','PARTIALLY_PAID')", Long.class, sold.policyNumber());
        UUID claimId = UUID.randomUUID();
        LocalDate died = LocalDate.now();

        asTenant(tenant, () -> { policyApi.dischargeForSettledClaim(sold.policyNumber(), null, null, died, claimId,
            "claims:" + claimId); return null; });

        PolicyView policy = asTenant(tenant, () -> policyApi.getPolicy(sold.policyNumber()));
        assertThat(policy.status()).isEqualTo(tz.co.nlolo.lifeplatform.policy.api.PolicyStatus.ACTIVE);
        PolicyEducationTermsView terms = asTenant(tenant, () -> policyApi.educationTerms(sold.policyNumber())).orElseThrow();
        assertThat(terms.eventDate()).isEqualTo(died);
        assertThat(terms.eventClaimId()).isEqualTo(claimId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM policy.coverage WHERE policy_number = ? AND active",
            Long.class, sold.policyNumber())).isZero();                      // death and critical illness both ended
        assertThat(events.stream(tz.co.nlolo.lifeplatform.DomainEventEnvelope.class)
                .filter(e -> e.eventType().equals("policy.PremiumsEnded")))
            .singleElement()
            .satisfies(e -> {
                @SuppressWarnings("unchecked")
                Map<String, Object> payload = (Map<String, Object>) e.payload();
                assertThat(payload).containsEntry("after", died.toString()).containsEntry("waiveArrears", true);
            });
        // Billing heard it: nothing is left owed, the arrears included -- and no arrears case is left open.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.premium_invoice WHERE policy_number = ?"
            + " AND status IN ('DUE','IN_GRACE','OVERDUE','PARTIALLY_PAID')", Long.class, sold.policyNumber())).isZero();
        // Billing raises the year ahead; every one is waived -- the first premium too, raised at issue and never paid,
        // an arrear due on or before the event that only waiveArrears reaches.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.premium_invoice WHERE policy_number = ?"
            + " AND status = 'WAIVED'", Long.class, sold.policyNumber())).isEqualTo(unpaidBefore);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.premium_invoice WHERE policy_number = ?"
            + " AND status = 'WAIVED' AND due_date <= ?", Long.class, sold.policyNumber(), died))
            .as("an arrear due on or before the event").isPositive();

        // The paid claim still reads the cover it was paid on; a second event is refused by name.
        assertThat(asTenant(tenant, () -> policyApi.claimableCover(sold.policyNumber(), null, null, died, "DEATH"))
            .amount()).isEqualByComparingTo("75000000");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> asTenant(tenant, () -> policyApi.claimableCover(
                sold.policyNumber(), null, null, died.plusDays(1), "CRITICAL_ILLNESS")))
            .isInstanceOf(tz.co.nlolo.lifeplatform.policy.api.InvalidPolicyStateException.class)
            .hasMessageContaining("already paid its one claim");

        // A redelivered settlement changes nothing; a different claim is refused.
        asTenant(tenant, () -> { policyApi.dischargeForSettledClaim(sold.policyNumber(), null, null, died, claimId,
            "claims:" + claimId); return null; });
        assertThat(events.stream(tz.co.nlolo.lifeplatform.DomainEventEnvelope.class)
            .filter(e -> e.eventType().equals("policy.PremiumsEnded")).count()).isEqualTo(1);
        UUID another = UUID.randomUUID();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> asTenant(tenant, () -> {
                policyApi.dischargeForSettledClaim(sold.policyNumber(), null, null, died, another, "claims:" + another);
                return null; }))
            .hasMessageContaining("already paid its one claim");
    }

    /** A 100,000,000 target over five years, monthly, with critical illness and no disability, as a lump sum. */
    private static EducationChoice withCriticalIllness() {
        return new EducationChoice(EducationQuoteInput.Mode.TARGET, TARGET, false, true, null,
            EducationQuoteInput.Payout.LUMP_SUM, null, null);
    }

    private record Sold(String policyNumber, EducationQuote formula) {}

    /** Opened by staff for a client nobody's agent registered (direct), the choice recorded, then decided. */
    private Sold sell(UUID tenant, DecisionOutcome outcome, BigDecimal loading) {
        return sell(tenant, outcome, loading, withCriticalIllness());
    }

    private Sold sell(UUID tenant, DecisionOutcome outcome, BigDecimal loading, EducationChoice choice) {
        UUID[] product = asTenant(tenant, () -> EducationTestFixtures.publish(productApi, EducationBasis.bumacoSample()));
        UUID parent = people.person(tenant, 30, Sex.FEMALE);
        UUID caseId = asTenant(tenant, () -> underwritingApi.openCase(parent, product[0], product[1], TARGET, "TZS", null,
            new ProposalDetails(null, null, "Test", LocalDate.now(), 60, null, "MONTHLY", List.of(), null),
            "staff-opener").caseId());
        asTenant(tenant, () -> underwritingApi.recordEducationChoice(caseId, choice, "staff-opener"));
        EducationQuote formula = asTenant(tenant, () -> underwritingApi.educationQuote(caseId)).orElseThrow();
        people.decide(tenant, caseId, outcome, loading);
        String policyNumber = asTenant(tenant, () -> policyApi.searchPolicies(parent, null, null, null, null,
            PageRequest.of(0, 5)).getContent().get(0).policyNumber());
        return new Sold(policyNumber, formula);
    }

    @Test
    void anAcceptedCaseIsIssuedAtTheFormulaPremiumAndKeepsItsTerms() {
        UUID tenant = UUID.randomUUID();
        Sold sold = sell(tenant, DecisionOutcome.ACCEPT, null);

        // The formula itself, asked directly: the case's quote is the product's, on the direct basis.
        EducationQuote direct = asTenant(tenant, () -> productApi.quoteEducation(
            policyApi.getPolicy(sold.policyNumber()).productVersionId(),
            new EducationQuoteInput(EducationQuoteInput.Mode.TARGET, TARGET, 5, PremiumFrequency.MONTHLY,
                EducationQuoteInput.Channel.DIRECT, false, true, BigDecimal.ZERO, EducationQuoteInput.Payout.LUMP_SUM,
                null, null), 30));
        assertThat(sold.formula().premium()).isEqualByComparingTo(direct.premium());

        PolicyView policy = asTenant(tenant, () -> policyApi.getPolicy(sold.policyNumber()));
        assertThat(policy.premiumAmount()).isEqualByComparingTo(direct.premium());
        assertThat(policy.premiumFrequency()).isEqualTo("MONTHLY");
        assertThat(policy.sumAssuredAmount()).isEqualByComparingTo(TARGET);
        assertThat(policy.policyTermMonths()).isEqualTo(60);

        PolicyEducationTermsView terms = asTenant(tenant, () -> policyApi.educationTerms(sold.policyNumber())).orElseThrow();
        assertThat(terms.mode()).isEqualTo("TARGET");
        assertThat(terms.ci()).isTrue();
        assertThat(terms.ptd()).isFalse();
        assertThat(terms.payout()).isEqualTo("LUMP_SUM");
        assertThat(terms.channel()).isEqualTo("DIRECT");
        assertThat(terms.maturityFund()).isEqualByComparingTo(TARGET);
        assertThat(terms.immediateBenefit()).isEqualByComparingTo("75000000");
        assertThat(terms.instalmentAmount()).isNull();
        assertThat(terms.instalmentCount()).isZero();
        assertThat(terms.formulaPremium()).isEqualByComparingTo(direct.premium());
        // A direct sale was priced with no commission, so it carries none (2026-12-18).
        assertThat(terms.commissionFirstYear()).isZero();
        assertThat(terms.commissionRenewal()).isZero();

        // Death and the chosen critical illness, each at 75% of the target; disability was not chosen, so not covered.
        Map<String, BigDecimal> covers = jdbc.queryForList(
                "SELECT benefit_type, sum_assured_amount FROM policy.coverage WHERE policy_number = ? AND active",
                sold.policyNumber()).stream()
            .collect(Collectors.toMap(r -> (String) r.get("benefit_type"), r -> (BigDecimal) r.get("sum_assured_amount")));
        assertThat(covers).containsOnlyKeys("DEATH", "CRITICAL_ILLNESS");
        assertThat(covers.get("DEATH")).isEqualByComparingTo("75000000");
        assertThat(covers.get("CRITICAL_ILLNESS")).isEqualByComparingTo("75000000");
    }

    /** The underwriter's loading goes on top of the formula's premium, rounded as the rated path rounds it. */
    @Test
    void aLoadingIsChargedOnTopOfTheFormulaPremium() {
        UUID tenant = UUID.randomUUID();
        Sold sold = sell(tenant, DecisionOutcome.LOADED, new BigDecimal("50"));

        PolicyView policy = asTenant(tenant, () -> policyApi.getPolicy(sold.policyNumber()));
        assertThat(policy.premiumAmount()).isEqualByComparingTo(
            sold.formula().premium().multiply(new BigDecimal("1.5")).setScale(2, RoundingMode.HALF_UP));
        PolicyEducationTermsView terms = asTenant(tenant, () -> policyApi.educationTerms(sold.policyNumber())).orElseThrow();
        assertThat(terms.formulaPremium()).isEqualByComparingTo(sold.formula().premium());
    }

    /**
     * Task 4: the maturity pays the education fund the formula priced -- with 3% inflation protection over five years,
     * the target grown to the fund -- read from the policy's terms, not the sum assured.
     */
    @Test
    void theMaturityPaysTheInflationProtectedFund() {
        UUID tenant = UUID.randomUUID();
        Sold sold = sell(tenant, DecisionOutcome.ACCEPT, null, new EducationChoice(EducationQuoteInput.Mode.TARGET,
            TARGET, false, false, new BigDecimal("3"), EducationQuoteInput.Payout.LUMP_SUM, null, null));

        PolicyEducationTermsView terms = asTenant(tenant, () -> policyApi.educationTerms(sold.policyNumber())).orElseThrow();
        // 100,000,000 x 1.03^5 = 115,927,407.43
        assertThat(terms.maturityFund()).isEqualByComparingTo(sold.formula().maturityFund());
        assertThat(terms.maturityFund()).isEqualByComparingTo("115927407.43");
        assertThat(asTenant(tenant, () -> policyApi.getPolicy(sold.policyNumber())).sumAssuredAmount())
            .isEqualByComparingTo(TARGET);

        List<PayoutInstalmentView> maturity = asTenant(tenant, () -> benefitPayoutApi.listForPolicy(sold.policyNumber()))
            .stream().filter(i -> i.kind() == PayoutKind.MATURITY).toList();
        assertThat(maturity).singleElement().satisfies(m -> {
            assertThat(m.originalAmount()).isEqualByComparingTo("115927407.43");
            assertThat(m.dueDate()).isEqualTo(asTenant(tenant, () -> policyApi.getPolicy(sold.policyNumber())).maturityDate());
        });
    }
}

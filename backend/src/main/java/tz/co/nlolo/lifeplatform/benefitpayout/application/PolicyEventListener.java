package tz.co.nlolo.lifeplatform.benefitpayout.application;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tz.co.nlolo.lifeplatform.DomainEventEnvelope;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The policy lifecycle, as it affects what is owed: issuance makes the schedule exist, a lapse
 * withdraws it, reinstatement brings back what is still ahead, a paid-up conversion shrinks it and
 * a surrender ends it.
 *
 * <p>Envelope-only, so {@code billing}, {@code claims} and {@code payment} never become
 * compile-time dependencies of this module.
 */
// An explicit bean name because five other modules declare a PolicyEventListener, and two beans
// sharing one default name fail application startup outright.
@Component("benefitpayoutPolicyEventListener")
public class PolicyEventListener {

    private final BenefitPayoutApiImpl api;
    private final EnvelopeRunner runner;

    public PolicyEventListener(BenefitPayoutApiImpl api, EnvelopeRunner runner) {
        this.api = api;
        this.runner = runner;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT,
        condition = "{'policy.PolicyIssued', 'policy.PolicyLapsed', 'policy.PolicyMadePaidUp', 'policy.PolicyReinstated', 'policy.PolicySurrendered', 'policy.PremiumsEnded', 'policy.EducationParentDied'}.contains(#p0.eventType())")
    public void onDomainEvent(DomainEventEnvelope<?> envelope) {
        switch (envelope.eventType()) {
            case "policy.PolicyIssued" -> withTenant(envelope, p -> api.expandForIssuedPolicy(
                (String) p.get("policyNumber"),
                (UUID) p.get("productVersionId"),
                // The day premiums run from (2026-12-18): the day cover starts, so the tally asks for the premiums a
                // plan started in the past really owed. Absent on an older event, the issue date.
                LocalDate.parse((String) (p.get("premiumsFrom") != null ? p.get("premiumsFrom") : p.get("issueDate"))),
                p.get("premiumPayingUntil") != null ? LocalDate.parse((String) p.get("premiumPayingUntil")) : null,
                (String) p.get("premiumFrequency")));

            // A lapsed policy is off risk, so nothing dated from the lapse onwards is owed. The
            // rows are CANCELLED rather than deleted, because reinstatement brings them back and
            // because a customer asking why a benefit never arrived deserves an answer.
            case "policy.PolicyLapsed" -> withTenant(envelope, p -> api.cancelFuture(
                (String) p.get("policyNumber"), day(p, "lapsedAt"), BenefitPayoutApiImpl.LAPSE_REASON));

            case "policy.PolicyReinstated" -> withTenant(envelope, p -> api.restoreAfterReinstatement(
                (String) p.get("policyNumber"), day(p, "reinstatedAt")));

            // Reduced cover, not ended cover: the schedule survives, every figure on it shrinks by
            // the same proportion the sum assured did.
            case "policy.PolicyMadePaidUp" -> withTenant(envelope, p -> api.restateForPaidUp(
                (String) p.get("policyNumber"),
                money(p, "paidUpSumAssured"),
                money(p, "originalSumAssured")));

            // No premium is owed after the date (a funeral plan's free cover; an education plan's paid claim, which
            // waives the arrears too -- Step 3). Without this the maturity was held for premiums nobody owes.
            case "policy.PremiumsEnded" -> withTenant(envelope, p -> api.endPremiumsAfter(
                (String) p.get("policyNumber"), LocalDate.parse((String) p.get("after")),
                Boolean.TRUE.equals(p.get("waiveArrears"))));

            // The parent died during an education plan's instalment years (Step 4): the rest go to the beneficiary.
            case "policy.EducationParentDied" -> withTenant(envelope, p -> api.payBeneficiaryFromNowOn(
                (String) p.get("policyNumber")));

            // The contract is bought back in full. Nothing further is owed under it, including a
            // maturity the customer would otherwise have reached.
            case "policy.PolicySurrendered" -> withTenant(envelope, p -> api.cancelFuture(
                (String) p.get("policyNumber"), BenefitPayoutApiImpl.BEGINNING,
                "Policy surrendered"));

            default -> { /* not ours */ }
        }
    }

    /** An {@code Instant} on the envelope, read as the calendar day the schedule is dated in. */
    /**
     * The CIVIL day an instant falls on, in Dar es Salaam -- the day every due date on the schedule
     * is written in, and the zone policy and communication use for the same question.
     *
     * <p>It was UTC, three hours behind. Between midnight and 03:00 local time that put a lapse on
     * the previous day, so the lapse cancelled from yesterday and a reinstatement then revived the
     * instalment dated the lapse day itself -- benefit for a day nobody was covered. Caught only
     * because a test happened to run inside that window.
     */
    private static final ZoneId CIVIL_ZONE = ZoneId.of("Africa/Dar_es_Salaam");

    private static LocalDate day(Map<String, Object> payload, String key) {
        return Instant.parse((String) payload.get(key)).atZone(CIVIL_ZONE).toLocalDate();
    }

    /** A {@code {amount, currencyCode}} figure. The currency is the policy's throughout, so only
     *  the amount is needed here -- a restatement is a ratio, not a conversion. */
    private static BigDecimal money(Map<String, Object> payload, String key) {
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) payload.get(key);
        return new BigDecimal((String) m.get("amount"));
    }

    private void withTenant(DomainEventEnvelope<?> envelope, Consumer<Map<String, Object>> handler) {
        runner.run(envelope, handler);
    }
}

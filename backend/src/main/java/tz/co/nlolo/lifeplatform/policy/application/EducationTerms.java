package tz.co.nlolo.lifeplatform.policy.application;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tz.co.nlolo.lifeplatform.policy.api.InvalidPolicyStateException;
import tz.co.nlolo.lifeplatform.policy.api.PolicyEducationTermsView;
import tz.co.nlolo.lifeplatform.policy.domain.Coverage;
import tz.co.nlolo.lifeplatform.policy.domain.PolicyEducationTerms;
import tz.co.nlolo.lifeplatform.policy.infrastructure.CoverageRepository;
import tz.co.nlolo.lifeplatform.policy.infrastructure.PolicyEducationTermsRepository;
import tz.co.nlolo.lifeplatform.product.api.BenefitType;

/**
 * An education-formula policy's terms (education formula cover, Step 2; policy V46), written once by issuance in its own
 * transaction, straight after the policy.
 *
 * <p><b>The riders are the customer's.</b> Issuance writes a cover row for every benefit the version offers -- death,
 * and disability and critical illness where the product sells them -- each at 75% of the target. A rider the customer
 * did not choose was not priced, so its row is removed here. Deleting is safe: the row was created moments ago in this
 * same transaction, a coverage has no end of its own, and nothing references a coverage row.
 */
@Component
class EducationTerms {

    private final PolicyEducationTermsRepository terms;
    private final CoverageRepository coverages;

    EducationTerms(PolicyEducationTermsRepository terms, CoverageRepository coverages) {
        this.terms = terms;
        this.coverages = coverages;
    }

    void recordAtIssue(UUID tenantId, PolicyEducationTermsView view, String recordedBy) {
        if (terms.existsById(view.policyNumber())) {
            throw new InvalidPolicyStateException("Policy " + view.policyNumber() + " already has its education terms");
        }
        terms.save(new PolicyEducationTerms(tenantId, view, recordedBy));
        List<Coverage> unchosen = coverages.findByPolicyNumberAndActiveTrue(view.policyNumber()).stream()
            .filter(c -> (!view.ptd() && BenefitType.DISABILITY.name().equals(c.getBenefitType()))
                || (!view.ci() && BenefitType.CRITICAL_ILLNESS.name().equals(c.getBenefitType())))
            .toList();
        coverages.deleteAll(unchosen);
    }

    /**
     * The plan's one insured event was paid (Step 3): record it and end every event cover -- death, disability and
     * critical illness -- since only one is ever paid. True when premiums now stop; false on a redelivery of the same
     * claim. A different claim is refused: the plan has already paid.
     */
    boolean dischargeForEvent(String policyNumber, UUID claimId, java.time.LocalDate dateOfEvent) {
        PolicyEducationTerms row = terms.findById(policyNumber).orElseThrow(() -> new InvalidPolicyStateException(
            "Education policy " + policyNumber + " has no education terms, so its claim cannot be recorded"));
        if (row.getEventClaimId() != null && !row.getEventClaimId().equals(claimId)) {
            throw new InvalidPolicyStateException("Education policy " + policyNumber + " already paid its one claim ("
                + row.getEventClaimId() + ", for an event on " + row.getEventDate() + "); claim " + claimId
                + " cannot be paid as well");
        }
        if (!row.recordEvent(claimId, dateOfEvent)) return false;
        terms.save(row);
        for (Coverage cover : coverages.findByPolicyNumberAndActiveTrue(policyNumber)) {
            cover.end();
            coverages.save(cover);
        }
        return true;
    }

    /**
     * What a claim on a plan that has paid its event may read (Step 3): the paid claim itself -- dated the event --
     * still reads the cover it was paid on, ended or not, so its own pages keep their amount; any other is refused by
     * name. Empty when no event is recorded, and the ordinary rule applies.
     */
    Optional<Coverage> coverAfterEvent(String policyNumber, java.time.LocalDate asOf, String benefitType) {
        Optional<PolicyEducationTerms> paid = terms.findById(policyNumber).filter(t -> t.getEventClaimId() != null);
        if (paid.isEmpty()) return Optional.empty();
        java.time.LocalDate eventDate = paid.get().getEventDate();
        if (!eventDate.equals(asOf)) {
            throw new InvalidPolicyStateException("This education plan already paid its one claim, for an event on "
                + eventDate + ": it pays once, and the education money is still paid at the end of the term");
        }
        return coverages.findByPolicyNumberAndBenefitType(policyNumber, benefitType).stream().findFirst();
    }

    /** Whether this plan has paid its one event -- a lapse no longer applies to it. */
    boolean eventPaid(String policyNumber) {
        return terms.findById(policyNumber).map(t -> t.getEventClaimId() != null).orElse(false);
    }

    /** The terms row of an education plan, for the payout-phase changes below. */
    Optional<PolicyEducationTerms> row(String policyNumber) {
        return terms.findById(policyNumber);
    }

    void save(PolicyEducationTerms row) {
        terms.save(row);
    }

    Optional<PolicyEducationTermsView> read(String policyNumber) {
        return terms.findById(policyNumber).map(PolicyEducationTerms::toView);
    }
}

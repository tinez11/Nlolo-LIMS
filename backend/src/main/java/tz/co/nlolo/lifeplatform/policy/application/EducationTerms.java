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

    Optional<PolicyEducationTermsView> read(String policyNumber) {
        return terms.findById(policyNumber).map(PolicyEducationTerms::toView);
    }
}

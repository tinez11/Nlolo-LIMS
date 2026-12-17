package tz.co.nlolo.lifeplatform.product.application;

import org.springframework.stereotype.Component;
import tz.co.nlolo.lifeplatform.product.api.EducationBasis;
import tz.co.nlolo.lifeplatform.product.domain.EducationTermsEntity;
import tz.co.nlolo.lifeplatform.product.infrastructure.EducationTermsRepository;

import java.util.UUID;

/**
 * An education-formula version's assumptions (V36), kept out of ProductApiImpl's constructor as UnitLinkedTermsStore
 * is. Called only from inside ProductApiImpl's transactions, and read only after the category says EDUCATION_SAVINGS,
 * so no test class that never publishes one needs V36.
 */
@Component
class EducationTermsStore {

    private final EducationTermsRepository terms;

    EducationTermsStore(EducationTermsRepository terms) {
        this.terms = terms;
    }

    /** Nothing for a version not priced by the formula -- its absence IS that. */
    void persist(UUID tenantId, UUID productVersionId, EducationBasis basis) {
        if (basis == null || !basis.education()) {
            return;
        }
        terms.save(new EducationTermsEntity(tenantId, productVersionId, basis));
    }

    EducationBasis read(UUID productVersionId) {
        return terms.findById(productVersionId).map(EducationTermsEntity::toBasis).orElse(EducationBasis.none());
    }
}

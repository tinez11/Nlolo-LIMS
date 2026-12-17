package tz.co.nlolo.lifeplatform.product.infrastructure;

import java.util.UUID;

/** An education-formula read for a version not priced by the formula: a 404 with its own errorCode. */
class NotAnEducationFormulaProductException extends RuntimeException {
    NotAnEducationFormulaProductException(UUID versionId) {
        super("Product version " + versionId + " is not priced by the education formula");
    }
}

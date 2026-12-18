package tz.co.nlolo.lifeplatform.underwriting.infrastructure;

import java.util.UUID;

/** No education choice on this case -- also the answer for every case that is not an education plan's. */
class EducationChoiceNotFoundException extends RuntimeException {
    EducationChoiceNotFoundException(UUID caseId) {
        super("Case " + caseId + " has no education choice");
    }
}

package tz.co.nlolo.lifeplatform.policy.infrastructure;

/** No education terms on this policy -- also the answer for every policy that is not an education plan's. */
class EducationTermsNotFoundException extends RuntimeException {
    EducationTermsNotFoundException(String policyNumber) {
        super("Policy " + policyNumber + " has no education terms");
    }
}

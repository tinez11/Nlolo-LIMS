package tz.co.nlolo.lifeplatform.policy.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;
import tz.co.nlolo.lifeplatform.policy.domain.PolicyEducationTerms;

/** Keyed on the policy number; RLS keeps each tenant to its own rows. */
public interface PolicyEducationTermsRepository extends JpaRepository<PolicyEducationTerms, String> {}

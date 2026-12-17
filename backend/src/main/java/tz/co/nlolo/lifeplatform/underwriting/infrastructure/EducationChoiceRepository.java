package tz.co.nlolo.lifeplatform.underwriting.infrastructure;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import tz.co.nlolo.lifeplatform.underwriting.domain.EducationChoiceEntity;

public interface EducationChoiceRepository extends JpaRepository<EducationChoiceEntity, UUID> {}

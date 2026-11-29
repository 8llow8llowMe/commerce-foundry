package com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.CsHandoffAlertEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CsHandoffAlertRepository extends JpaRepository<CsHandoffAlertEntity, Long> {
}

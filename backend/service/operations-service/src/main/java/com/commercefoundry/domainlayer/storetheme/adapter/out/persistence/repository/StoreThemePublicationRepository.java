package com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.entity.StoreThemePublicationEntity;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StoreThemePublicationRepository extends JpaRepository<StoreThemePublicationEntity, Long> {
    Optional<StoreThemePublicationEntity> findFirstByOrderByRevisionDesc();
    Page<StoreThemePublicationEntity> findAllByOrderByRevisionDesc(Pageable pageable);
}

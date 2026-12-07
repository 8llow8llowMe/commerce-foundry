package com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PagePublicationEntity;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

public interface PagePublicationRepository extends Repository<PagePublicationEntity, PagePublicationEntity.Key> {
    Optional<PagePublicationEntity> findFirstByPageIdOrderByVersionNumberDesc(long pageId);

    long countByPageIdAndVersionNumberLessThanEqual(long pageId, int latestVersion);

    Page<PagePublicationEntity> findByPageIdAndVersionNumberLessThanEqualOrderByVersionNumberDesc(
        long pageId, int latestVersion, Pageable pageable);
}

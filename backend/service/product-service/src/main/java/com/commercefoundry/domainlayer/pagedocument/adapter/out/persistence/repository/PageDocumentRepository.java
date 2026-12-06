package com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentEntity;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.QueryHints;

public interface PageDocumentRepository extends JpaRepository<PageDocumentEntity, Long> {
    Optional<PageDocumentEntity> findBySlug(String slug);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "0"))
    Optional<PageDocumentEntity> findLockedBySlug(String slug);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "0"))
    Optional<PageDocumentEntity> findLockedById(long id);
}

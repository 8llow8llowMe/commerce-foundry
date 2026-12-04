package com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence;

import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentVersionEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.repository.PageDocumentRepository;
import com.commercefoundry.domainlayer.pagedocument.application.port.out.PageDocumentRepositoryPort;
import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.persistence.util.ConstraintViolations;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceException;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class PageDocumentRepositoryAdapter implements PageDocumentRepositoryPort {
    private final PageDocumentRepository pages;
    private final EntityManager entityManager;

    @Override
    public void insert(Page page) {
        try {
            entityManager.persist(PageDocumentEntity.create(page));
            entityManager.flush();
        } catch (PersistenceException exception) {
            if (ConstraintViolations.violates(exception, PageDocumentEntity.SLUG_UNIQUE_CONSTRAINT)) {
                throw new PageDocumentException(PageDocumentException.Reason.SLUG_CONFLICT);
            }
            throw exception;
        }
    }

    @Override
    public Optional<Page> findBySlugForUpdate(PageSlug slug) {
        Optional<PageDocumentEntity> locked;
        try {
            locked = pages.findLockedBySlug(slug.value());
        } catch (PessimisticLockingFailureException exception) {
            throw new PageDocumentException(PageDocumentException.Reason.VERSION_CONFLICT);
        }
        // 이미 읽은 관리 엔티티도 잠금을 얻은 뒤 DB의 현재 버전으로 다시 읽는다.
        locked.ifPresent(entity -> entityManager.refresh(entity, LockModeType.PESSIMISTIC_WRITE));
        return locked.map(PageDocumentEntity::toDomain);
    }

    @Override
    public void updateLatestVersion(Page page) {
        // 앞서 같은 트랜잭션에서 읽고 잠근 엔티티가 영속성 컨텍스트에 있다.
        entityManager.find(PageDocumentEntity.class, page.id()).updateLatestVersion(page);
        entityManager.flush();
    }

    @Override
    public void insertVersion(PageVersion version) {
        entityManager.persist(PageDocumentVersionEntity.create(version));
        entityManager.flush();
    }

    @Override
    public Optional<PageVersion> findVersion(PageSlug slug, int version) {
        return pages.findBySlug(slug.value()).map(PageDocumentEntity::toDomain)
            .map(page -> entityManager.find(PageDocumentVersionEntity.class, new PageDocumentVersionEntity.Key(page.id(), version)))
            .map(PageDocumentVersionEntity::toDomain);
    }
}

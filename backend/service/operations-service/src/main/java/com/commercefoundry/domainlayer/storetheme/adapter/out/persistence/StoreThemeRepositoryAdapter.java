package com.commercefoundry.domainlayer.storetheme.adapter.out.persistence;

import com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.entity.StoreThemeEntity;
import com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.entity.StoreThemePublicationEntity;
import com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.repository.StoreThemePublicationRepository;
import com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.repository.StoreThemeRepository;
import com.commercefoundry.domainlayer.storetheme.application.exception.StoreThemeErrorCode;
import com.commercefoundry.domainlayer.storetheme.application.exception.StoreThemeException;
import com.commercefoundry.domainlayer.storetheme.application.port.out.StoreThemeRepositoryPort;
import com.commercefoundry.domainlayer.storetheme.domain.model.StoreTheme;
import com.commercefoundry.domainlayer.storetheme.domain.model.StoreTheme.Publication;
import com.commercefoundry.persistence.util.ConstraintViolations;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class StoreThemeRepositoryAdapter implements StoreThemeRepositoryPort {
    private final StoreThemeRepository themes;
    private final StoreThemePublicationRepository publications;
    private final EntityManager entityManager;

    @Override
    public StoreTheme detail() {
        return themes.findById(StoreThemeEntity.SINGLETON_ID).map(StoreThemeEntity::toDomain).orElseGet(StoreTheme::empty);
    }

    @Override
    public Optional<Publication> published() {
        return publications.findFirstByOrderByRevisionDesc().map(StoreThemePublicationEntity::toDomain);
    }

    @Override
    public Page<Publication> history(Pageable pageable) {
        return publications.findAllByOrderByRevisionDesc(pageable).map(StoreThemePublicationEntity::toDomain);
    }

    @Override
    @Transactional
    public StoreTheme saveDraft(Long expectedVersion, Map<String, String> tokens) {
        var existing = themes.findById(StoreThemeEntity.SINGLETON_ID);
        if (existing.isPresent()) {
            var entity = existing.orElseThrow();
            var current = entity.toDomain();
            checkVersion(current, expectedVersion);
            return update(entity, current.save(tokens));
        }

        var empty = StoreTheme.empty();
        checkVersion(empty, expectedVersion);
        try {
            return themes.saveAndFlush(StoreThemeEntity.create(empty.save(tokens))).toDomain();
        } catch (DataIntegrityViolationException exception) {
            if (ConstraintViolations.violates(exception, "store_theme_pkey")) {
                throw new StoreThemeException(StoreThemeErrorCode.CONFLICT, exception);
            }
            throw exception;
        }
    }

    @Override
    @Transactional
    public StoreTheme publish(long expectedVersion, long actorMemberId, Instant now) {
        var entity = requireDraft();
        var current = entity.toDomain();
        checkVersion(current, expectedVersion);
        if (current.publishedRevision() != null && current.matchesPublished(publication(current.publishedRevision()))) {
            return current;
        }
        var publication = current.nextPublication(actorMemberId, now);
        // 버전 UPDATE를 먼저 flush한다. 같은 편집 버전의 경쟁 요청은 게시 이력을 쓰기 전에 탈락한다.
        var updated = update(entity, current.publish(publication));
        entityManager.persist(StoreThemePublicationEntity.create(publication));
        return updated;
    }

    @Override
    @Transactional
    public StoreTheme restore(long expectedVersion, long revision) {
        var entity = requireDraft();
        var current = entity.toDomain();
        checkVersion(current, expectedVersion);
        if (current.publishedRevision() == null || revision > current.publishedRevision()) {
            throw new StoreThemeException(StoreThemeErrorCode.REVISION_NOT_FOUND);
        }
        return update(entity, current.save(publication(revision).tokens()));
    }

    private StoreThemeEntity requireDraft() {
        return themes.findById(StoreThemeEntity.SINGLETON_ID)
            .orElseThrow(() -> new StoreThemeException(StoreThemeErrorCode.NO_DRAFT));
    }

    private Publication publication(long revision) {
        return publications.findById(revision).map(StoreThemePublicationEntity::toDomain)
            .orElseThrow(() -> new StoreThemeException(StoreThemeErrorCode.REVISION_NOT_FOUND));
    }

    private StoreTheme update(StoreThemeEntity entity, StoreTheme changed) {
        entity.apply(changed);
        try {
            return themes.saveAndFlush(entity).toDomain();
        } catch (OptimisticLockingFailureException exception) {
            throw new StoreThemeException(StoreThemeErrorCode.CONFLICT, exception);
        }
    }

    private static void checkVersion(StoreTheme theme, Long expectedVersion) {
        if (!Objects.equals(theme.version(), expectedVersion)) {
            throw new StoreThemeException(StoreThemeErrorCode.CONFLICT);
        }
    }
}

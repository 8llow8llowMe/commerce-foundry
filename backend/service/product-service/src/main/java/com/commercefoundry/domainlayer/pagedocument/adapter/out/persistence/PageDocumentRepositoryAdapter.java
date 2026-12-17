package com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence;

import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentAssetEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentVersionAssetEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentVersionEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PagePublicationEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.repository.PageDocumentAssetRepository;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.repository.PageDocumentRepository;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.repository.PageDocumentVersionRepository;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.repository.PagePublicationRepository;
import com.commercefoundry.domainlayer.pagedocument.application.port.out.PageDocumentRepositoryPort;
import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageAssetMediaType;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageAsset;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PagePublication;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersionSummary;
import com.commercefoundry.persistence.util.ConstraintViolations;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceException;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class PageDocumentRepositoryAdapter implements PageDocumentRepositoryPort {
    private final PageDocumentRepository pages;
    private final PageDocumentVersionRepository versions;
    private final PagePublicationRepository publications;
    private final PageDocumentAssetRepository assets;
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
        return lock(() -> pages.findLockedBySlug(slug.value()));
    }

    @Override
    public Optional<Page> findByIdForUpdate(long pageId) {
        return lock(() -> pages.findLockedById(pageId));
    }

    @Override
    public Optional<Page> findById(long pageId) {
        return pages.findById(pageId).map(PageDocumentEntity::toDomain);
    }

    private Optional<Page> lock(Supplier<Optional<PageDocumentEntity>> query) {
        try {
            var locked = query.get();
            // 이미 읽은 관리 엔티티도 잠금을 얻은 뒤 DB의 현재 버전으로 다시 읽는다.
            locked.ifPresent(entity -> entityManager.refresh(entity, LockModeType.PESSIMISTIC_WRITE));
            return locked.map(PageDocumentEntity::toDomain);
        } catch (PessimisticLockingFailureException exception) {
            throw new PageDocumentException(PageDocumentException.Reason.VERSION_CONFLICT);
        }
    }

    @Override
    public void updateLatestVersion(Page page) {
        // 앞서 같은 트랜잭션에서 읽고 잠근 엔티티가 영속성 컨텍스트에 있다.
        entityManager.find(PageDocumentEntity.class, page.id()).updateLatestVersion(page);
        entityManager.flush();
    }

    /** 참조 행은 정렬해 넣는다 — 같은 문서는 같은 순서의 배치가 된다. 버전 · 참조를 한 번의 flush 로 내보낸다(jdbc batch_size 50). */
    @Override
    public void insertVersion(PageVersion version, Set<UUID> imageAssetIds) {
        entityManager.persist(PageDocumentVersionEntity.create(version));
        imageAssetIds.stream().sorted()
            .forEach(assetId -> entityManager.persist(PageDocumentVersionAssetEntity.create(version.pageId(), version.version(), assetId)));
        entityManager.flush();
    }

    @Override
    public void insertPublication(PagePublication publication) {
        entityManager.persist(PagePublicationEntity.create(publication));
        entityManager.flush();
    }

    @Override
    public Optional<PagePublication> findPublication(long pageId, int version) {
        var key = new PagePublicationEntity.Key(pageId, version);
        return Optional.ofNullable(entityManager.find(PagePublicationEntity.class, key))
            .map(PagePublicationEntity::toDomain);
    }

    @Override
    public Optional<PagePublication> findLatestPublication(long pageId) {
        return publications.findFirstByPageIdOrderByVersionNumberDesc(pageId).map(PagePublicationEntity::toDomain);
    }

    @Override
    public org.springframework.data.domain.Page<PagePublication> findPublications(long pageId, int latestVersion, Pageable pageable) {
        if (pageable.getOffset() >= latestVersion) {
            // 게시 건수는 문서 번호를 넘지 않는다. JPA의 정수 offset 한도를 넘는 요청에도 총계를 보존한다.
            return new PageImpl<>(List.of(), pageable, publications.countByPageIdAndVersionNumberLessThanEqual(pageId, latestVersion));
        }
        return publications.findByPageIdAndVersionNumberLessThanEqualOrderByVersionNumberDesc(pageId, latestVersion, pageable)
            .map(PagePublicationEntity::toDomain);
    }

    @Override
    public Optional<PageVersion> findVersion(PageSlug slug, int version) {
        return pages.findBySlug(slug.value()).map(PageDocumentEntity::toDomain)
            .flatMap(page -> findVersion(page.id(), version));
    }

    @Override
    public Optional<PageVersion> findVersion(long pageId, int version) {
        var key = new PageDocumentVersionEntity.Key(pageId, version);
        return Optional.ofNullable(entityManager.find(PageDocumentVersionEntity.class, key))
            .map(PageDocumentVersionEntity::toDomain);
    }

    @Override
    public List<PageVersionSummary> findVersionSummaries(long pageId, int firstVersion, int lastVersion) {
        return versions.findByPageIdAndVersionNumberBetweenOrderByVersionNumberDesc(pageId, firstVersion, lastVersion);
    }

    @Override
    public Optional<String> findPublishedDocumentJson(PageSlug slug) {
        return versions.findPublishedDocumentJson(slug.value());
    }

    @Override
    public Set<UUID> findImageAssetIds(long pageId, Collection<UUID> assetIds) {
        if (assetIds.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(assets.findOwnedAssetIds(pageId, PageAssetMediaType.IMAGE, assetIds));
    }

    @Override
    public void insertImageAsset(PageImageAsset asset) {
        try {
            entityManager.persist(PageDocumentAssetEntity.create(asset));
            entityManager.flush();
        } catch (PersistenceException exception) {
            if (ConstraintViolations.violates(exception, PageDocumentAssetEntity.UPLOAD_KEY_UNIQUE_CONSTRAINT)
                || ConstraintViolations.violates(exception, PageDocumentAssetEntity.OBJECT_KEY_UNIQUE_CONSTRAINT)) {
                throw new PageDocumentException(PageDocumentException.Reason.ASSET_DUPLICATE);
            }
            throw exception;
        }
    }

    @Override
    public Optional<PageImageAsset> findImageAssetByUploadKey(UUID uploadKey) {
        return assets.findByUploadKey(uploadKey).map(PageDocumentAssetEntity::toDomain);
    }

    @Override
    public Optional<PageImageAsset> findImageAsset(long pageId, UUID assetId) {
        return assets.findByAssetIdAndPageIdAndMediaType(assetId, pageId, PageAssetMediaType.IMAGE).map(PageDocumentAssetEntity::toDomain);
    }

    @Override
    public Optional<PageImageAsset> findPublishedImageAsset(PageSlug slug, UUID assetId) {
        return assets.findPublishedBySlug(slug.value(), assetId, PageAssetMediaType.IMAGE).map(PageDocumentAssetEntity::toDomain);
    }
}

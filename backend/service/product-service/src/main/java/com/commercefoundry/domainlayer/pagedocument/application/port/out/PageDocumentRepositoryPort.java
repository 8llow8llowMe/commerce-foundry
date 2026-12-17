package com.commercefoundry.domainlayer.pagedocument.application.port.out;

import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageAsset;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PagePublication;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersionSummary;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Pageable;

public interface PageDocumentRepositoryPort {
    void insert(Page page);

    Optional<Page> findBySlugForUpdate(PageSlug slug);

    Optional<Page> findByIdForUpdate(long pageId);

    Optional<Page> findById(long pageId);

    void updateLatestVersion(Page page);

    /**
     * 불변 문서 버전과 그 버전이 참조한 이미지 자산 행을 호출한 트랜잭션에서 함께 넣는다 (#75). 버전을 만드는 생성 · 편집 · 복원이 모두 이 메서드를 거치므로
     * 참조 기록을 빠뜨릴 수 없다. 스키마 1 과 이미지가 없는 문서는 빈 집합이다.
     */
    void insertVersion(PageVersion version, Set<UUID> imageAssetIds);

    void insertPublication(PagePublication publication);

    Optional<PagePublication> findPublication(long pageId, int version);

    Optional<PagePublication> findLatestPublication(long pageId);

    org.springframework.data.domain.Page<PagePublication> findPublications(long pageId, int latestVersion, Pageable pageable);

    Optional<PageVersion> findVersion(PageSlug slug, int version);

    Optional<PageVersion> findVersion(long pageId, int version);

    List<PageVersionSummary> findVersionSummaries(long pageId, int firstVersion, int lastVersion);
    Optional<String> findPublishedDocumentJson(PageSlug slug);

    /** 주어진 자산 중 해당 페이지가 소유한 이미지 자산 아이디. 없는 자산과 다른 페이지 · 다른 종류의 자산은 빠진다. */
    Set<UUID> findImageAssetIds(long pageId, Collection<UUID> assetIds);

    /** 확정 이미지 원장 행을 넣는다. 같은 업로드 키 · 객체 키가 이미 있으면 {@code ASSET_DUPLICATE} 다 — 호출한 트랜잭션은 다시 쓸 수 없다. */
    void insertImageAsset(PageImageAsset asset);

    Optional<PageImageAsset> findImageAssetByUploadKey(UUID uploadKey);

    /** 해당 페이지가 소유한 이미지 자산. 다른 페이지의 자산은 없는 자산과 같다. */
    Optional<PageImageAsset> findImageAsset(long pageId, UUID assetId);

    /** 해당 slug 페이지의 현재 게시본이 참조하는 이미지 자산. 미게시 · 이전 게시본에만 있음 · 다른 페이지 자산 · 없는 자산은 모두 비어 있다. */
    Optional<PageImageAsset> findPublishedImageAsset(PageSlug slug, UUID assetId);
}

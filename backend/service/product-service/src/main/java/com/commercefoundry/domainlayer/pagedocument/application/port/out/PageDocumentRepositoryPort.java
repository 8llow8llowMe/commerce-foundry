package com.commercefoundry.domainlayer.pagedocument.application.port.out;

import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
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

    void insertVersion(PageVersion version);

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
}

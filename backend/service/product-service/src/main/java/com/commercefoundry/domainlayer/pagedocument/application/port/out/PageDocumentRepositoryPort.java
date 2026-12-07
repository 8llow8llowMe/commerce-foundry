package com.commercefoundry.domainlayer.pagedocument.application.port.out;

import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PagePublication;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersionSummary;
import java.util.List;
import java.util.Optional;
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

}

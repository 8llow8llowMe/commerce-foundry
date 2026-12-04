package com.commercefoundry.domainlayer.pagedocument.application.port.out;

import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import java.util.Optional;

public interface PageDocumentRepositoryPort {
    void insert(Page page);

    Optional<Page> findBySlugForUpdate(PageSlug slug);

    void updateLatestVersion(Page page);

    void insertVersion(PageVersion version);

    Optional<PageVersion> findVersion(PageSlug slug, int version);
}

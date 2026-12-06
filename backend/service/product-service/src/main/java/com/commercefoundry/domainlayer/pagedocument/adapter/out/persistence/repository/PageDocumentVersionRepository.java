package com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentVersionEntity;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersionSummary;
import java.util.List;
import org.springframework.data.repository.Repository;

public interface PageDocumentVersionRepository extends Repository<PageDocumentVersionEntity, PageDocumentVersionEntity.Key> {

    List<PageVersionSummary> findByPageIdAndVersionNumberBetweenOrderByVersionNumberDesc(long pageId, int firstVersion, int lastVersion);
}

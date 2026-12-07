package com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentVersionEntity;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersionSummary;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface PageDocumentVersionRepository extends Repository<PageDocumentVersionEntity, PageDocumentVersionEntity.Key> {

    List<PageVersionSummary> findByPageIdAndVersionNumberBetweenOrderByVersionNumberDesc(long pageId, int firstVersion, int lastVersion);
    @Query("""
        select snapshot.documentJson
        from PageDocumentEntity document, PageDocumentVersionEntity snapshot
        where document.slug = :slug
          and snapshot.pageId = document.id
          and snapshot.versionNumber = (
              select max(publication.versionNumber)
              from PagePublicationEntity publication
              where publication.pageId = document.id
          )
        """)
    Optional<String> findPublishedDocumentJson(String slug);
}

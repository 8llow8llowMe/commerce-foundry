package com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.pagedocument.domain.model.PagePublication;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@IdClass(PagePublicationEntity.Key.class)
@Table(name = "page_document_publication", comment = "페이지 문서 버전별 최초 게시 이력",
    check = @CheckConstraint(name = "ck_page_document_publication_positive",
        constraint = "version_number > 0 and published_by > 0"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PagePublicationEntity {
    @Id
    @Column(comment = "페이지 아이디 (FK: page_document_version.page_id, version_number와 복합)")
    private Long pageId;

    @Id
    @Column(comment = "게시한 문서 버전 (FK: page_document_version.version_number, page_id와 복합)")
    private Integer versionNumber;

    @Column(nullable = false, comment = "최초 게시 관리자 아이디 (외부 FK: auth.member.id)")
    private long publishedBy;

    @Column(nullable = false, comment = "최초 게시 시각 (UTC)")
    private Instant publishedAt;

    public static PagePublicationEntity create(PagePublication publication) {
        var entity = new PagePublicationEntity();
        entity.pageId = publication.pageId();
        entity.versionNumber = publication.version();
        entity.publishedBy = publication.publishedBy();
        entity.publishedAt = publication.publishedAt();
        return entity;
    }

    public PagePublication toDomain() {
        return new PagePublication(pageId, versionNumber, publishedBy, publishedAt);
    }

    public record Key(Long pageId, Integer versionNumber) implements Serializable {
    }
}

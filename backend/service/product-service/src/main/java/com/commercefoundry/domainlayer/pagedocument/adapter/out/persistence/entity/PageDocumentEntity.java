package com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "page_document", comment = "페이지 문서 초안 루트",
    uniqueConstraints = @UniqueConstraint(name = PageDocumentEntity.SLUG_UNIQUE_CONSTRAINT, columnNames = "slug"),
    check = @CheckConstraint(name = "ck_page_document_latest_version", constraint = "latest_version > 0"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PageDocumentEntity {
    public static final String SLUG_UNIQUE_CONSTRAINT = "uk_page_document_slug";

    @Id
    @Column(comment = "페이지 아이디 (Snowflake)")
    private Long id;

    @Column(nullable = false, updatable = false, length = 80, comment = "생성 뒤 고정되는 페이지 slug")
    private String slug;

    @Column(nullable = false, comment = "최신 문서 버전 번호")
    private int latestVersion;

    public static PageDocumentEntity create(Page page) {
        var entity = new PageDocumentEntity();
        entity.id = page.id();
        entity.slug = page.slug().value();
        entity.latestVersion = page.latestVersion();
        return entity;
    }

    public Page toDomain() {
        return new Page(id, new PageSlug(slug), latestVersion);
    }

    public void updateLatestVersion(Page page) {
        latestVersion = page.latestVersion();
    }
}

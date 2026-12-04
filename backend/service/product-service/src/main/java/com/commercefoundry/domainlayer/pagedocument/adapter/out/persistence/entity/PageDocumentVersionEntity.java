package com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Immutable
@IdClass(PageDocumentVersionEntity.Key.class)
@Table(name = "page_document_version", comment = "페이지별 불변 문서 버전",
    check = {
        @CheckConstraint(name = "ck_page_document_version_positive", constraint = "version_number > 0 and schema_version > 0 and authored_by > 0"),
        @CheckConstraint(name = "ck_page_document_version_payload_size", constraint = "octet_length(document_json) between 1 and 65536")
    })
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PageDocumentVersionEntity {
    @Id
    @Column(comment = "페이지 아이디 (FK: page_document.id)")
    private Long pageId;

    @Id
    @Column(comment = "페이지 안 문서 버전 번호")
    private Integer versionNumber;

    @Column(nullable = false, length = 100, comment = "해당 버전의 페이지 제목 (평문)")
    private String title;

    @Column(nullable = false, comment = "JSON 문서 스키마 버전")
    private int schemaVersion;

    @JdbcTypeCode(SqlTypes.LONG32VARCHAR)
    @Column(nullable = false, comment = "검증한 JSON 문서 원문 (UTF-8 최대 64 KiB)")
    private String documentJson;

    @Column(nullable = false, comment = "작성 관리자 아이디 (외부 FK: auth.member.id)")
    private long authoredBy;

    @Column(nullable = false, comment = "작성 시각 (UTC)")
    private Instant createdAt;

    public static PageDocumentVersionEntity create(PageVersion version) {
        var entity = new PageDocumentVersionEntity();
        entity.pageId = version.pageId();
        entity.versionNumber = version.version();
        entity.title = version.title();
        entity.schemaVersion = version.schemaVersion();
        entity.documentJson = version.documentJson();
        entity.authoredBy = version.authoredBy();
        entity.createdAt = version.createdAt();
        return entity;
    }

    public PageVersion toDomain() {
        return new PageVersion(pageId, versionNumber, title, schemaVersion, documentJson, authoredBy, createdAt);
    }

    public record Key(Long pageId, Integer versionNumber) implements Serializable {
    }
}

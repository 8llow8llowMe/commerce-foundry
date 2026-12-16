package com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.pagedocument.domain.model.PageAssetMediaType;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/** 페이지가 소유한 비공개 이미지 자산 원장. 확정한 행은 바꾸거나 지우지 않는다 — 문서의 {@code assetId}가 이 행을 가리킨다. */
@Entity
@Immutable
@Table(name = "page_document_asset", comment = "페이지가 소유한 비공개 이미지 자산 (불변)",
    uniqueConstraints = @UniqueConstraint(name = PageDocumentAssetEntity.OBJECT_KEY_UNIQUE_CONSTRAINT, columnNames = "object_key"),
    check = {
        @CheckConstraint(name = "ck_page_document_asset_positive", constraint = "uploaded_by > 0"),
        @CheckConstraint(name = "ck_page_document_asset_content_length", constraint = "content_length between 1 and 10485760")
    })
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PageDocumentAssetEntity {
    public static final String OBJECT_KEY_UNIQUE_CONSTRAINT = "uk_page_document_asset_object_key";

    @Id
    @Column(comment = "자산 아이디 (문서 이미지 블록의 assetId)")
    private UUID assetId;

    @Column(nullable = false, comment = "소유 페이지 아이디 (FK: page_document.id)")
    private long pageId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16, comment = "자산 미디어 종류")
    private PageAssetMediaType mediaType;

    @Column(nullable = false, length = 20, comment = "확정한 콘텐츠 타입 (예: image/webp)")
    private String contentType;

    @Column(nullable = false, comment = "확정한 객체 크기 (바이트, 최대 10 MiB)")
    private long contentLength;

    @Column(nullable = false, length = 200, comment = "비공개 저장소 객체 키")
    private String objectKey;

    @Column(nullable = false, comment = "업로드 관리자 아이디 (외부 FK: auth.member.id)")
    private long uploadedBy;

    @Column(nullable = false, comment = "확정 시각 (UTC)")
    private Instant createdAt;
}

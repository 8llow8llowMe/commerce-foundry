package com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.pagedocument.domain.model.PageAssetMediaType;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageAsset;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageFormat;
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

/**
 * 페이지가 소유한 비공개 이미지 자산 원장. 확정한 행은 바꾸거나 지우지 않는다 — 문서의 {@code assetId}가 이 행을 가리킨다.
 * 자산 아이디는 확정할 때 서버가 따로 발급해 업로드 키와 다르고, 객체 키는 자산 아이디로 유추할 수 없다.
 */
@Entity
@Immutable
@Table(name = "page_document_asset", comment = "페이지가 소유한 비공개 이미지 자산 (불변)",
    uniqueConstraints = {
        @UniqueConstraint(name = PageDocumentAssetEntity.UPLOAD_KEY_UNIQUE_CONSTRAINT, columnNames = "upload_key"),
        @UniqueConstraint(name = PageDocumentAssetEntity.OBJECT_KEY_UNIQUE_CONSTRAINT, columnNames = "object_key")
    },
    check = {
        @CheckConstraint(name = "ck_page_document_asset_positive", constraint = "uploaded_by > 0 and page_id > 0"),
        @CheckConstraint(name = "ck_page_document_asset_content_type", constraint = "content_type in ('image/jpeg','image/png','image/webp')"),
        @CheckConstraint(name = "ck_page_document_asset_content_length", constraint = "content_length between 1 and 10485760")
    })
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PageDocumentAssetEntity {
    public static final String UPLOAD_KEY_UNIQUE_CONSTRAINT = "uk_page_document_asset_upload_key";
    public static final String OBJECT_KEY_UNIQUE_CONSTRAINT = "uk_page_document_asset_object_key";

    @Id
    @Column(comment = "자산 아이디 (확정 시 서버 발급, 문서 이미지 블록의 assetId)")
    private UUID assetId;

    @Column(nullable = false, comment = "확정한 업로드 키 — 같은 키 재확정이 같은 자산을 돌려준다")
    private UUID uploadKey;

    @Column(nullable = false, comment = "소유 페이지 아이디 (FK: page_document.id)")
    private Long pageId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16, comment = "자산 미디어 종류")
    private PageAssetMediaType mediaType;

    @Column(nullable = false, length = 20, comment = "확정한 콘텐츠 타입 (image/jpeg · image/png · image/webp)")
    private String contentType;

    @Column(nullable = false, comment = "확정한 객체 크기 (바이트, 최대 10 MiB)")
    private long contentLength;

    @Column(nullable = false, length = 200, comment = "비공개 저장소 객체 키 (자산 아이디로 유추할 수 없다)")
    private String objectKey;

    @Column(nullable = false, comment = "업로드 관리자 아이디 (외부 FK: auth.member.id)")
    private Long uploadedBy;

    @Column(nullable = false, comment = "확정 시각 (UTC)")
    private Instant createdAt;

    public static PageDocumentAssetEntity create(PageImageAsset asset) {
        var entity = new PageDocumentAssetEntity();
        entity.assetId = asset.assetId();
        entity.uploadKey = asset.uploadKey();
        entity.pageId = asset.pageId();
        entity.mediaType = PageAssetMediaType.IMAGE;
        entity.contentType = asset.format().contentType();
        entity.contentLength = asset.contentLength();
        entity.objectKey = asset.objectKey();
        entity.uploadedBy = asset.uploadedBy();
        entity.createdAt = asset.createdAt();
        return entity;
    }

    public PageImageAsset toDomain() {
        PageImageFormat format = PageImageFormat.ofContentType(contentType)
            .orElseThrow(() -> new IllegalStateException("페이지 이미지 원장의 콘텐츠 타입이 허용 형식이 아닙니다."));
        return new PageImageAsset(assetId, uploadKey, pageId, format, contentLength, objectKey, uploadedBy, createdAt);
    }
}

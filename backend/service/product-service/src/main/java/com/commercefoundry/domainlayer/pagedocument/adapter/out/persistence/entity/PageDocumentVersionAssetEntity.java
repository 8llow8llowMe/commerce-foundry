package com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity;

import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/**
 * 문서 버전이 저장 당시 참조한 이미지 자산 (#75). 버전을 만들 때 같은 트랜잭션에서 한 번 쓰고 바꾸거나 지우지 않는다 —
 * 익명 조회는 현재 게시 버전의 이 행이 있을 때만 바이트를 내준다.
 *
 * <p>기본 키 컬럼 순서({@code asset_id, page_id, version_number})는 {@code ProductSchemaSnapshotTest} 가 스냅숏과 대조해 고정하고,
 * 운영 DDL 도 그 스냅숏에서 옮긴다. 판정 쿼리는 세 컬럼 모두 등치라 순서와 무관한 점 조회이고, 선두가 {@code asset_id} 라
 * "이 자산을 아직 참조하는 버전이 있는가"(이후 정리 작업)도 같은 키가 덮는다. 키 매핑을 바꾸면 스냅숏 차이로 순서 변화를 확인한다.
 */
@Entity
@Immutable
@IdClass(PageDocumentVersionAssetEntity.Key.class)
@Table(name = "page_document_version_asset", comment = "페이지 문서 버전이 참조한 이미지 자산 (불변)",
    check = @CheckConstraint(name = "ck_page_document_version_asset_positive", constraint = "page_id > 0 and version_number > 0"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PageDocumentVersionAssetEntity {
    @Id
    @Column(comment = "참조한 자산 아이디 (FK: page_document_asset.asset_id)")
    private UUID assetId;

    @Id
    @Column(comment = "페이지 아이디 (FK: page_document_version.page_id, version_number와 복합)")
    private Long pageId;

    @Id
    @Column(comment = "참조한 문서 버전 (FK: page_document_version.version_number, page_id와 복합)")
    private Integer versionNumber;

    public static PageDocumentVersionAssetEntity create(long pageId, int versionNumber, UUID assetId) {
        var entity = new PageDocumentVersionAssetEntity();
        entity.assetId = assetId;
        entity.pageId = pageId;
        entity.versionNumber = versionNumber;
        return entity;
    }

    public record Key(UUID assetId, Long pageId, Integer versionNumber) implements Serializable {
    }
}

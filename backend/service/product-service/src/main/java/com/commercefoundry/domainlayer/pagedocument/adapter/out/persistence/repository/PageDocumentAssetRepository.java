package com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentAssetEntity;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageAssetMediaType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface PageDocumentAssetRepository extends Repository<PageDocumentAssetEntity, UUID> {

    /** 주어진 자산 중 해당 페이지가 소유한 해당 종류의 자산 아이디. 기본 키 조회라 문서 한 건의 상한(블록 60개)을 한 번에 묻는다. */
    @Query("""
        select asset.assetId
        from PageDocumentAssetEntity asset
        where asset.assetId in :assetIds
          and asset.pageId = :pageId
          and asset.mediaType = :mediaType
        """)
    List<UUID> findOwnedAssetIds(long pageId, PageAssetMediaType mediaType, Collection<UUID> assetIds);

    /** 업로드 키 유일 제약({@code uk_page_document_asset_upload_key})의 인덱스로 찾는다. */
    Optional<PageDocumentAssetEntity> findByUploadKey(UUID uploadKey);

    /** 기본 키로 찾고 소유 페이지 · 종류가 다르면 없는 자산과 같다. */
    Optional<PageDocumentAssetEntity> findByAssetIdAndPageIdAndMediaType(UUID assetId, Long pageId, PageAssetMediaType mediaType);

    /**
     * 해당 slug 페이지의 현재 게시본(가장 큰 게시 버전)이 참조하는 자산 (#75 익명 조회). 미게시면 {@code max} 가 null 이라 비어 있다.
     * 이전 게시본 · 미게시 초안에만 있는 참조, 다른 페이지 소유의 자산은 빠진다 — 자산의 소유 페이지도 다시 확인한다.
     * {@code uk_page_document_slug}, 게시 · 참조 · 자산 기본 키로 덮이는 점 조회다.
     */
    @Query("""
        select asset
        from PageDocumentEntity document, PageDocumentVersionAssetEntity reference, PageDocumentAssetEntity asset
        where document.slug = :slug
          and reference.pageId = document.id
          and reference.assetId = :assetId
          and reference.versionNumber = (
              select max(publication.versionNumber)
              from PagePublicationEntity publication
              where publication.pageId = document.id
          )
          and asset.assetId = reference.assetId
          and asset.pageId = document.id
          and asset.mediaType = :mediaType
        """)
    Optional<PageDocumentAssetEntity> findPublishedBySlug(String slug, UUID assetId, PageAssetMediaType mediaType);
}

package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 페이지 빌더 문서 쓰기 설정 (#75). 기본값은 {@code application.yml} 에 둔다.
 *
 * @param schemaV2WriteEnabled 스키마 2(이미지 블록) 문서의 생성 · 저장 · 게시 · 복원을 연다. 기본은 닫힘(false)이다 — 어드민 · 스토어프론트 읽기,
 *                             운영 DDL({@code product.page_document_asset}) 적용 뒤 배포 값 {@code PAGE_DOCUMENT_SCHEMA_V2_WRITE_ENABLED} 로 연다. 닫혀 있으면 네 쓰기 경로 모두 스키마 2 문서를
 *                             {@code PAGE_DOCUMENT_105}(400)로 거절하고, 이미 저장된 문서의 조회는 원문을 그대로 돌려준다
 */
@ConfigurationProperties(prefix = "page-document")
public record PageDocumentProperties(boolean schemaV2WriteEnabled) {
}

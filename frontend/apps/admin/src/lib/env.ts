/** 서버 전용. 브라우저는 게이트웨이를 직접 부르지 않는다. */
export const gatewayUrl = process.env.GATEWAY_URL ?? 'http://localhost:8000';

/** 법률 문서 생성 UI의 런타임 플래그. 운영 API는 자체 권한과 활성 조건을 확인한다. */
export const legalDraftGenerationEnabled =
  process.env.ADMIN_LEGAL_DRAFT_GENERATION_ENABLED === 'true';

/**
 * 페이지 편집기의 이미지 블록 추가·교체·대체 텍스트 편집 UI(#75 FE-2) 런타임 플래그. 정확히 `true`일 때만 켠다.
 * 꺼져 있어도 스키마 2 문서 열기·이미지 미리보기는 동작한다.
 * 화면 표시 플래그일 뿐 권한·업로드 차단 경계가 아니다. 플래그가 꺼져도 발급·확정 API는 BFF로 부를 수 있고,
 * 권한은 product-service `CATALOG_MANAGE`, 스키마 2 저장 허용은 `page-document.schema-v2-write-enabled`가 정본이다.
 */
export const pageImageBlockEnabled = process.env.ADMIN_PAGE_IMAGE_BLOCK_ENABLED === 'true';

/** 비공개 멀티파트 검증 화면을 서버에서 열 때만 사용한다. */
export function multipartLabEnabled(): boolean {
  return process.env.ADMIN_MULTIPART_LAB_ENABLED === 'true';
}

/**
 * 서버 전용. 메인 전시 미리보기(#71)가 iframe 으로 여는 스토어프론트 origin(예: https://example.com).
 * 비우면 개발에서는 http://localhost:3000, 운영에서는 미리보기를 끈다. 스토어프론트 `ADMIN_ORIGIN` 과 짝이다.
 */
export const storefrontOrigin =
  process.env.STOREFRONT_ORIGIN ||
  (process.env.NODE_ENV === 'production' ? undefined : 'http://localhost:3000');

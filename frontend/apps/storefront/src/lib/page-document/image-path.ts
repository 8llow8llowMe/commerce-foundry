/**
 * 게시 페이지 이미지(#75)의 같은 출처 경로. `<img src>` 를 만드는 쪽(렌더러)과 BFF 가 받는 쪽(route)이 이 파일 하나를 쓴다.
 * BE 계약: `GET /api/v1/pages/{slug}/assets/{assetId}` — `backend/docs/page-document-guide.md` "익명 게시 이미지 조회".
 */

/** slug 형식(1~80자, 소문자·숫자와 단일 하이픈). BE 초안 규칙과 같다 */
const SLUG_PATTERN = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;
const MAX_SLUG_LENGTH = 80;
/** 소문자 정규 UUID. 대문자 · 중괄호 · 하이픈 없는 형식은 받지 않는다(BE 도 404) */
const ASSET_ID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const IMAGE_PATH_PATTERN =
  /^\/api\/v1\/pages\/([a-z0-9]+(?:-[a-z0-9]+)*)\/assets\/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$/;

/** 익명 이미지 응답으로 받을 형식. BE 가 확정 때 검사한 JPEG · PNG · WebP 뿐이다 */
export const PAGE_IMAGE_CONTENT_TYPES = ['image/jpeg', 'image/png', 'image/webp'] as const;

export function isPageSlug(value: string): boolean {
  return value.length <= MAX_SLUG_LENGTH && SLUG_PATTERN.test(value);
}

export function isPageAssetId(value: unknown): value is string {
  return typeof value === 'string' && ASSET_ID_PATTERN.test(value);
}

/** 렌더러용 `<img src>`. 언어 접두어 없는 같은 출처 상대 경로다(proxy matcher 가 `/api` 를 건너뛴다). 형식이 틀리면 null */
export function pageImageSrc(slug: string, assetId: string): string | null {
  return isPageSlug(slug) && isPageAssetId(assetId)
    ? `/api/v1/pages/${slug}/assets/${assetId}`
    : null;
}

/**
 * BFF 가 받을 요청 경로인지. 원문 `pathname` 에 정확히 맞춘다 — 디코드 · 대소문자 접기 · 끝 슬래시 정리를 하지 않으므로
 * 퍼센트 인코딩 · 대문자 UUID · 끝 슬래시 변형은 모두 null(게이트웨이를 부르지 않고 404)이다. 맞으면 게이트웨이로 보낼 경로를 돌려준다.
 */
export function matchPageImagePath(pathname: string): string | null {
  const match = IMAGE_PATH_PATTERN.exec(pathname);
  if (!match || match[1]!.length > MAX_SLUG_LENGTH) return null;
  return pageImageSrc(match[1]!, match[2]!);
}

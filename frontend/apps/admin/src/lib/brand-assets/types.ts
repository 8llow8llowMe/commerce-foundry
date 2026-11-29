/**
 * 쇼핑몰 설정 > 브랜드 이미지(#601) — operations-service `BrandAssetAdminController`(BE #598).
 * 정본은 `backend/docs/store-brand-assets-guide.md`. 조회는 `SETTINGS_READ`, 업로드 · 저장 · 게시는 `SETTINGS_MANAGE` 이고 응답은 `no-store` 다.
 * 헤더 로고(`logo`) · 어두운 배경용 로고(`darkLogo`) · 사이트 아이콘(`icon`)을 한 초안으로 저장하고 게시한다.
 * 버전 · 작성자 식별자는 **10진 문자열**이다(메뉴 · 푸터의 숫자 버전과 다르다). 첫 상태는 버전 `"0"` · 빈 초안 · 게시본 null.
 */

export const BRAND_ASSETS_PATH = '/api/v1/admin/store/brand-assets';
export const BRAND_ASSETS_PUBLISH_PATH = `${BRAND_ASSETS_PATH}/publication`;
export const BRAND_ASSETS_HISTORY_PATH = `${BRAND_ASSETS_PATH}/publications`;
/** 관리자 미리보기 주소의 앞부분 — 이 경로로 시작하는 상대 주소만 `<img>` 로 그린다 */
export const BRAND_PREVIEW_PREFIX = `${BRAND_ASSETS_PATH}/uploads/`;

/** 업로드 종류(경로 마디, 대소문자 구분) */
export const BRAND_ASSET_KINDS = ['LOGO', 'DARK_LOGO', 'ICON'] as const;
export type BrandAssetKind = (typeof BRAND_ASSET_KINDS)[number];

export const uploadPathOf = (kind: BrandAssetKind) => `${BRAND_ASSETS_PATH}/uploads/${kind}`;

/** 입력 상한 — BE 검증과 같다(Java String 길이 = UTF-16 단위, JS `length` 와 같다) */
export const LIMITS = { altText: 160, uploadBytes: 1024 * 1024, historyPage: 10 } as const;

/** 버전 충돌(경합) */
export const VERSION_CONFLICT = 'STORE_BRAND_020';

/** 저장 · 게시본의 자산 하나. previewUrl 은 관리자 세션으로만 읽는 미리보기 주소다 */
export type BrandAsset = { assetId: string; altText: string; previewUrl: string };

export type BrandAssets = {
  logo: BrandAsset | null;
  darkLogo: BrandAsset | null;
  icon: BrandAsset | null;
};

/** 게시 · 되돌리기 이력 한 줄. 되돌린 게시본이면 restoredFromVersion 이 원래 게시본의 버전이다 */
export type BrandPublication = {
  version: string;
  actorMemberId: string;
  createdAt: string;
  restoredFromVersion: string | null;
  assets: BrandAssets;
};

/** 상세 — version 은 다음 편집 · 게시에 보낼 기준이다 */
export type BrandAssetsDetail = {
  version: string;
  draft: BrandAssets;
  /** 지금 공개 중인 게시본. 게시한 적 없으면 null */
  publication: BrandPublication | null;
};

/** PUT — 초안 전체 교체. 생략 · null 은 그 칸을 비운다. 대체 텍스트는 null 이 아니라 문자열(아이콘은 빈 값 가능) */
export type BrandDraftRequest = {
  expectedVersion: string;
  assets: {
    logo: { assetId: string; altText: string } | null;
    darkLogo: { assetId: string; altText: string } | null;
    icon: { assetId: string; altText: string } | null;
  };
};

/** POST `/publication` — restoreVersion 이 있으면 그 과거 게시본을 새 버전으로 다시 게시한다(초안은 그대로) */
export type BrandPublishRequest = { expectedVersion: string; restoreVersion?: string };

/** POST `/uploads/{kind}` 응답 */
export type BrandUpload = { assetId: string; previewUrl: string };

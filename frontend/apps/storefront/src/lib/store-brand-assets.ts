import { unstable_rethrow } from 'next/navigation';
import { cache } from 'react';
import { serverFetch } from '@/lib/server-api';

/**
 * 게시한 브랜드 이미지(#601 · BE #598 `GET /api/v1/store/brand-assets`). 정본은 `backend/docs/store-brand-assets-guide.md`.
 * 헤더 로고(`logo`)와 사이트 아이콘(`icon`)만 쓴다. 어두운 배경용 로고(`darkLogo`)는 스토어프론트에 어두운 테마가 없어 읽지 않는다.
 * 미게시는 404 가 아니라 버전 `"0"` 과 null 필드다. 게시본이 없거나 읽지 못하면 텍스트 워드마크(`brand.name`)와 기본 아이콘을 쓴다.
 */

/** 공개 이미지 하나. url 은 게시 버전이 들어간 같은 origin 상대 경로다(BFF 가 중계한다) */
export type BrandImage = { url: string; altText: string };

export type StoreBrandAssets = {
  version: string;
  logo: BrandImage | null;
  icon: BrandImage | null;
};

/**
 * - published: 게시본(로고 · 아이콘을 모두 비워 게시했을 수도 있다 — 그때는 둘 다 null)
 * - unpublished: 아직 게시한 적 없음(버전 `"0"`)
 * - unavailable: 장애 · 시간 초과 · 모양 불일치
 */
export type StoreBrandAssetsState =
  | { kind: 'published'; assets: StoreBrandAssets }
  | { kind: 'unpublished' }
  | { kind: 'unavailable' };

export const STORE_BRAND_ASSETS_PATH = '/api/v1/store/brand-assets';
/** 공개 이미지 주소의 앞부분 — 이 경로로 시작하는 상대 경로만 받는다 */
export const BRAND_IMAGE_PREFIX = `${STORE_BRAND_ASSETS_PATH}/images/`;
/** 헤더는 모든 화면에 붙는다 — 게이트웨이가 늦어도 화면 전체가 붙잡히지 않게 끊는다(메뉴 · 푸터와 같다) */
export const STORE_BRAND_ASSETS_TIMEOUT_MS = 3000;
/** 대체 텍스트 상한 — BE 검증과 같다 */
export const ALT_TEXT_MAX = 160;

const VERSION = /^(0|[1-9]\d{0,18})$/;

/**
 * 공개 이미지 주소. `/api/v1/store/brand-assets/images/` 로 시작하는 같은 origin 상대 경로이고,
 * 그 뒤는 영문 · 숫자 · `-` · `_` 마디만(`.` · `..` · 질의 · 다른 호스트 없음) 받는다. 아니면 null(그 자산을 그리지 않는다).
 */
export function safeBrandImageUrl(url: unknown): string | null {
  if (typeof url !== 'string' || url.length > 512 || !url.startsWith(BRAND_IMAGE_PREFIX))
    return null;
  return /^[A-Za-z0-9_-]+(\/[A-Za-z0-9_-]+)*$/.test(url.slice(BRAND_IMAGE_PREFIX.length))
    ? url
    : null;
}

/** 자산 하나. 모양이 틀리면(주소 · 대체 텍스트) null — 그 자산만 버리고 기본 표시를 쓴다 */
export function readBrandImage(value: unknown): BrandImage | null {
  if (typeof value !== 'object' || value === null) return null;
  const record = value as Record<string, unknown>;
  const url = safeBrandImageUrl(record.url);
  if (!url || typeof record.altText !== 'string') return null;
  const altText = record.altText.trim();
  return altText.length <= ALT_TEXT_MAX ? { url, altText } : null;
}

/** 응답 data → 게시 이미지. 버전이 틀리면 null(장애). 자산 하나가 틀리면 그 자산만 null 이다 */
export function readStoreBrandAssets(body: unknown): StoreBrandAssets | null {
  if (typeof body !== 'object' || body === null) return null;
  const record = body as Record<string, unknown>;
  if (typeof record.version !== 'string' || !VERSION.test(record.version)) return null;
  return {
    version: record.version,
    logo: readBrandImage(record.logo),
    icon: readBrandImage(record.icon),
  };
}

/** 응답 data → 상태. 버전 `"0"` 은 미게시다 */
export function storeBrandAssetsStateOf(body: unknown): StoreBrandAssetsState {
  const assets = readStoreBrandAssets(body);
  if (!assets) return { kind: 'unavailable' };
  return assets.version === '0' ? { kind: 'unpublished' } : { kind: 'published', assets };
}

/** 헤더 로고 — 게시본의 logo 가 있으면 그것, 아니면 null(텍스트 워드마크) */
export function headerLogoOf(state: StoreBrandAssetsState): BrandImage | null {
  return state.kind === 'published' ? state.assets.logo : null;
}

/**
 * 메타데이터 아이콘. 게시본의 icon 이 있으면 탭 아이콘 · 홈 화면 아이콘으로, 없으면 undefined(지정하지 않음 — 기존 동작).
 * 주소에 게시 버전이 들어 있어 교체 · 되돌리기 뒤에는 새 주소라 브라우저 캐시가 저절로 바뀐다.
 */
export function iconsOf(
  state: StoreBrandAssetsState,
): { icon: { url: string; type: string }[]; apple: { url: string }[] } | undefined {
  const icon = state.kind === 'published' ? state.assets.icon : null;
  return icon
    ? { icon: [{ url: icon.url, type: 'image/png' }], apple: [{ url: icon.url }] }
    : undefined;
}

/**
 * 지금 게시한 브랜드 이미지. 공개 · 사용자 무관이라 토큰 없이 부른다.
 * 캐시하지 않는다(BE 계약 no-store) — 게시 · 되돌리기 직후 다음 요청부터 새 주소가 나간다.
 * 같은 요청 안의 레이아웃 · 메타데이터는 React `cache` 로 한 번만 부른다.
 */
export const loadStoreBrandAssets = cache(async (): Promise<StoreBrandAssetsState> => {
  try {
    const body = await serverFetch<unknown>(
      STORE_BRAND_ASSETS_PATH,
      { cache: 'no-store', signal: AbortSignal.timeout(STORE_BRAND_ASSETS_TIMEOUT_MS) },
      { anonymous: true },
    );
    return storeBrandAssetsStateOf(body);
  } catch (cause) {
    // 동적 렌더 전환 같은 Next 내부 신호는 삼키지 않는다
    unstable_rethrow(cause);
    return { kind: 'unavailable' };
  }
});

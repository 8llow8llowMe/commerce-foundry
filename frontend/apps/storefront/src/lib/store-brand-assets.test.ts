import { ApiError } from '@cf/api-client';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  headerLogoOf,
  iconsOf,
  loadStoreBrandAssets,
  readBrandImage,
  readStoreBrandAssets,
  safeBrandImageUrl,
  STORE_BRAND_ASSETS_PATH,
  storeBrandAssetsStateOf,
} from './store-brand-assets';

const serverFetch = vi.hoisted(() => vi.fn());
vi.mock('@/lib/server-api', () => ({ serverFetch }));

beforeEach(() => serverFetch.mockReset());

const ID = '0b6f3c1e-8d2a-4c55-9e0f-3a1b2c3d4e5f';
const LOGO_URL = `/api/v1/store/brand-assets/images/7/LOGO/${ID}`;
const ICON_URL = `/api/v1/store/brand-assets/images/7/ICON/${ID}`;

const published = {
  version: '7',
  logo: { url: LOGO_URL, altText: ' 쇼핑몰 로고 ' },
  darkLogo: { url: `/api/v1/store/brand-assets/images/7/DARK_LOGO/${ID}`, altText: '어두운' },
  icon: { url: ICON_URL, altText: '' },
};

describe('safeBrandImageUrl', () => {
  it('공개 이미지 경로의 상대 주소만 그대로', () => {
    expect(safeBrandImageUrl(LOGO_URL)).toBe(LOGO_URL);
  });

  it.each([
    `https://example.com${LOGO_URL}`,
    `//example.com${LOGO_URL}`,
    '/api/v1/store/brand-assets/images/',
    '/api/v1/store/brand-assets/images/7/../../admin',
    `/api/v1/store/brand-assets/images/7/LOGO/${ID}?x=1`,
    `/api/v1/store/brand-assets/images/7/LOGO/${ID}/`,
    '/api/v1/admin/store/brand-assets/uploads/LOGO/x',
    'javascript:alert(1)',
    `/api/v1/store/brand-assets/images/7/LOGO/${'a'.repeat(600)}`,
    null,
    7,
  ])('%s 는 null', (url) => {
    expect(safeBrandImageUrl(url)).toBeNull();
  });
});

describe('readBrandImage', () => {
  it('대체 텍스트 앞뒤 공백을 지운다. 빈 대체 텍스트도 받는다(아이콘)', () => {
    expect(readBrandImage({ url: LOGO_URL, altText: ' 로고 ' })).toEqual({
      url: LOGO_URL,
      altText: '로고',
    });
    expect(readBrandImage({ url: ICON_URL, altText: '' })).toEqual({ url: ICON_URL, altText: '' });
  });

  it('주소 · 대체 텍스트가 틀리면 null', () => {
    expect(readBrandImage(null)).toBeNull();
    expect(readBrandImage({ url: 'https://example.com/a.png', altText: '로고' })).toBeNull();
    expect(readBrandImage({ url: LOGO_URL, altText: null })).toBeNull();
    expect(readBrandImage({ url: LOGO_URL, altText: 'a'.repeat(161) })).toBeNull();
    expect(readBrandImage({ url: LOGO_URL, altText: 'a'.repeat(160) })).not.toBeNull();
  });
});

describe('readStoreBrandAssets', () => {
  it('로고 · 아이콘만 읽고 어두운 로고는 버린다', () => {
    expect(readStoreBrandAssets(published)).toEqual({
      version: '7',
      logo: { url: LOGO_URL, altText: '쇼핑몰 로고' },
      icon: { url: ICON_URL, altText: '' },
    });
  });

  it('자산 하나가 틀리면 그 자산만 null', () => {
    expect(
      readStoreBrandAssets({ ...published, logo: { url: '/elsewhere.png', altText: 'x' } }),
    ).toMatchObject({ version: '7', logo: null, icon: { url: ICON_URL } });
  });

  it.each([null, 'x', {}, { version: 7 }, { version: '-1' }, { version: '01' }])(
    '버전이 틀리면 null: %j',
    (body) => {
      expect(readStoreBrandAssets(body)).toBeNull();
    },
  );
});

describe('storeBrandAssetsStateOf', () => {
  it('버전 0 은 미게시, 그 밖은 게시본, 모양이 다르면 장애', () => {
    expect(
      storeBrandAssetsStateOf({ version: '0', logo: null, darkLogo: null, icon: null }),
    ).toEqual({ kind: 'unpublished' });
    expect(storeBrandAssetsStateOf(published).kind).toBe('published');
    expect(storeBrandAssetsStateOf({ logo: null })).toEqual({ kind: 'unavailable' });
  });
});

describe('headerLogoOf · iconsOf', () => {
  const state = storeBrandAssetsStateOf(published);

  it('게시본의 로고 · 아이콘을 쓴다', () => {
    expect(headerLogoOf(state)).toEqual({ url: LOGO_URL, altText: '쇼핑몰 로고' });
    expect(iconsOf(state)).toEqual({
      icon: [{ url: ICON_URL, type: 'image/png' }],
      apple: [{ url: ICON_URL }],
    });
  });

  it('게시본이 아니거나 비어 있으면 지정하지 않는다(텍스트 워드마크 · 기본 아이콘)', () => {
    expect(headerLogoOf({ kind: 'unpublished' })).toBeNull();
    expect(headerLogoOf({ kind: 'unavailable' })).toBeNull();
    expect(iconsOf({ kind: 'unavailable' })).toBeUndefined();
    const empty = storeBrandAssetsStateOf({ version: '8', logo: null, darkLogo: null, icon: null });
    expect(empty.kind).toBe('published');
    expect(headerLogoOf(empty)).toBeNull();
    expect(iconsOf(empty)).toBeUndefined();
  });
});

describe('loadStoreBrandAssets', () => {
  it('토큰 없이 캐시하지 않고 시간 제한을 걸어 부른다', async () => {
    serverFetch.mockResolvedValue(published);
    await expect(loadStoreBrandAssets()).resolves.toMatchObject({ kind: 'published' });
    const [path, init, options] = serverFetch.mock.calls[0]!;
    expect(path).toBe(STORE_BRAND_ASSETS_PATH);
    expect(init).toMatchObject({ cache: 'no-store' });
    expect(init.signal).toBeInstanceOf(AbortSignal);
    expect(options).toEqual({ anonymous: true });
  });

  it('조회 실패는 장애다(따로 실패 — 화면은 텍스트 워드마크로 그린다)', async () => {
    serverFetch.mockRejectedValueOnce(new ApiError('unavailable', 503, 'STORE_BRAND_030', null));
    await expect(loadStoreBrandAssets()).resolves.toEqual({ kind: 'unavailable' });
    serverFetch.mockRejectedValueOnce(new ApiError('network', null, null, null));
    await expect(loadStoreBrandAssets()).resolves.toEqual({ kind: 'unavailable' });
  });
});

import { brand } from '@cf/brand';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { StoreBrandAssetsState } from '@/lib/store-brand-assets';

// generateMetadata 의 사이트 아이콘(#601) — 게시한 아이콘이 있을 때만 icons 를 내고, 없으면 키 자체를 두지 않는다(기존 동작)

const brandAssets = vi.hoisted(() => vi.fn<() => Promise<unknown>>());
// 레이아웃이 들여오는 서버 모듈 — 컴파일러가 바꿔 주는 자리라 테스트에서는 대신한다(호출하지 않는다)
vi.mock('next/root-params', () => ({ locale: async () => 'ko' }));
vi.mock('@/lib/server-api', () => ({ serverFetch: vi.fn() }));
vi.mock('@/lib/i18n/server', () => ({
  getI18n: async () => ({ locale: 'ko', content: brand.content.ko }),
  localeHomeHref: () => '/',
}));
vi.mock('@/lib/store-profile', () => ({
  loadStoreProfile: async () => ({ kind: 'unregistered' }),
}));
vi.mock('@/lib/store-brand-assets', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/store-brand-assets')>()),
  loadStoreBrandAssets: brandAssets,
}));

const { generateMetadata } = await import('./layout');

const ICON = '/api/v1/store/brand-assets/images/4/ICON/a1b2c3d4-0000-4000-8000-000000000001';

beforeEach(() => brandAssets.mockReset());

describe('generateMetadata — 사이트 아이콘', () => {
  it('게시한 아이콘이 있으면 탭 · 홈 화면 아이콘으로 낸다', async () => {
    const state: StoreBrandAssetsState = {
      kind: 'published',
      assets: { version: '4', logo: null, icon: { url: ICON, altText: '' } },
    };
    brandAssets.mockResolvedValue(state);
    const metadata = await generateMetadata();
    expect(metadata.icons).toEqual({
      icon: [{ url: ICON, type: 'image/png' }],
      apple: [{ url: ICON }],
    });
  });

  it.each<StoreBrandAssetsState>([
    { kind: 'unpublished' },
    { kind: 'unavailable' },
    { kind: 'published', assets: { version: '5', logo: null, icon: null } },
  ])('아이콘이 없으면 icons 키를 두지 않는다: %j', async (state) => {
    brandAssets.mockResolvedValue(state);
    const metadata = await generateMetadata();
    expect('icons' in metadata).toBe(false);
    expect(metadata.title).toBeDefined();
  });
});

import { brand } from '@cf/brand';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { StoreBrandAssetsState } from '@/lib/store-brand-assets';
import { loadStoreThemeStyle } from '@/lib/store-theme';

// generateMetadata 의 사이트 아이콘(#601) — 게시한 아이콘이 있을 때만 icons 를 내고, 없으면 키 자체를 두지 않는다(기존 동작)

const brandAssets = vi.hoisted(() => vi.fn<() => Promise<unknown>>());
const themeResponse = vi.hoisted(() => vi.fn<() => Promise<unknown>>());
// 레이아웃이 들여오는 서버 모듈 — 컴파일러가 바꿔 주는 자리라 테스트에서는 대신한다(호출하지 않는다)
vi.mock('next/root-params', () => ({ locale: async () => 'ko' }));
vi.mock('next/navigation', async (importOriginal) => ({
  ...(await importOriginal<typeof import('next/navigation')>()),
  usePathname: () => '/',
  useRouter: () => ({ replace: vi.fn(), refresh: vi.fn() }),
}));
vi.mock('@/lib/auth/session', () => ({ hasSession: async () => false }));
vi.mock('@/lib/server-api', () => ({
  serverFetch: vi.fn(async (path: string) => {
    if (path === '/api/v1/store/theme') return themeResponse();
  }),
}));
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
vi.mock('@/lib/store-theme', () => ({ loadStoreThemeStyle: vi.fn() }));

const { default: LocaleLayout, generateMetadata } = await import('./layout');

const ICON = '/api/v1/store/brand-assets/images/4/ICON/a1b2c3d4-0000-4000-8000-000000000001';

beforeEach(() => {
  brandAssets.mockReset();
  themeResponse.mockReset();
  vi.mocked(loadStoreThemeStyle).mockReset();
});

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

describe('LocaleLayout — 게시 테마', () => {
  async function renderLayout(locale: 'ko' | 'en' = 'ko') {
    brandAssets.mockResolvedValue({ kind: 'unpublished' });
    const layout = await LocaleLayout({
      params: Promise.resolve({ locale }),
      children: <main>{locale === 'ko' ? '본문' : 'Content'}</main>,
    });
    return renderToStaticMarkup(layout);
  }

  describe.each(['ko', 'en'] as const)('%s 게시 테마 응답', (locale) => {
    const publishedTokens = {
      '--cf-color-bg': '#f3f6fb',
      '--cf-color-fg': '#1a1e25',
      '--cf-color-muted': '#e5eaf0',
      '--cf-color-muted-fg': '#454c55',
      '--cf-color-border': '#76818a',
      '--cf-color-primary': '#2b3c51',
      '--cf-color-primary-fg': '#fefefe',
      '--cf-color-danger': '#932c36',
      '--cf-color-accent': '#dce5ee',
      '--cf-color-accent-fg': '#252b33',
      '--cf-font-sans': 'Arial, sans-serif',
      '--cf-font-display': 'Georgia, serif',
      '--cf-font-serif': 'serif',
    };

    beforeEach(async () => {
      const { loadStoreThemeStyle: loadThemeFromApi } =
        await vi.importActual<typeof import('@/lib/store-theme')>('@/lib/store-theme');
      // 배포 코드는 출시 전 상태를 유지하고 이 시험에서만 활성화된 조회 경로를 연결한다.
      vi.mocked(loadStoreThemeStyle).mockImplementation(() => loadThemeFromApi(true));
    });

    it('허용된 게시 팔레트와 글꼴 슬롯을 첫 HTML에 반영한다', async () => {
      themeResponse.mockResolvedValue({ tokens: publishedTokens });

      const html = await renderLayout(locale);
      const root = html.match(/<html\b[^>]*>/)?.[0];

      expect(themeResponse).toHaveBeenCalledOnce();
      expect(root).toContain('lang="' + locale + '"');
      expect(root).toContain('style="');
      for (const [name, value] of Object.entries(publishedTokens)) {
        expect(root).toContain(name + ':' + value);
      }
      expect(html).toContain(locale === 'ko' ? '<main>본문</main>' : '<main>Content</main>');
    });

    it.each(['--cf-font-display', '--cf-font-serif'])(
      '%s에 외부 URL이 들어오면 게시 테마 전체를 적용하지 않는다',
      async (slot) => {
        themeResponse.mockResolvedValue({
          tokens: { ...publishedTokens, [slot]: 'url("https://fonts.example.com/external.woff2")' },
        });

        const html = await renderLayout(locale);
        const root = html.match(/<html\b[^>]*>/)?.[0];

        expect(themeResponse).toHaveBeenCalledOnce();
        expect(root).toBe('<html lang="' + locale + '">');
      },
    );
  });

  it('출시 전에는 테마를 끄고 루트 style 없이 그린다', async () => {
    vi.mocked(loadStoreThemeStyle).mockResolvedValue(undefined);

    const html = await renderLayout();

    expect(loadStoreThemeStyle).toHaveBeenCalledWith(false);
    expect(html).toContain('<html lang="ko">');
    expect(html).toContain('<main>본문</main>');
  });
});

describe('LocaleLayout — 비회원 상담 플래그', () => {
  afterEach(() => {
    vi.unstubAllEnvs();
    vi.resetModules();
  });

  it('요청마다 읽어 켜져 있을 때만 비로그인에 상담을 연다', async () => {
    brandAssets.mockResolvedValue({ kind: 'unpublished' });
    vi.stubEnv('STOREFRONT_SUPPORT_WIDGET_ENABLED', 'true');
    vi.resetModules();
    const { default: Layout } = await import('./layout');
    const entry = '>고객 상담</button>';
    const render = async () =>
      renderToStaticMarkup(
        await Layout({ params: Promise.resolve({ locale: 'ko' }), children: <main>본문</main> }),
      );

    expect(await render()).not.toContain(entry);
    vi.stubEnv('STOREFRONT_SUPPORT_GUEST_ENABLED', 'true');
    expect(await render()).toContain(entry);
    vi.stubEnv('STOREFRONT_SUPPORT_GUEST_ENABLED', 'false');
    expect(await render()).not.toContain(entry);
  });
});

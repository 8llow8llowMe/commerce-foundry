import { ApiError } from '@cf/api-client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { localeRouting } from '@/lib/i18n/config';
import PublicPage from './page';

const { serverFetch, notFound } = vi.hoisted(() => ({
  serverFetch: vi.fn(),
  notFound: vi.fn(() => {
    throw new Error('NOT_FOUND');
  }),
}));

vi.mock('@/lib/server-api', () => ({ serverFetch }));
vi.mock('next/navigation', () => ({ notFound, unstable_rethrow: vi.fn() }));
vi.mock('@/lib/env', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/env')>()),
  siteUrl: 'http://localhost',
  localeHosts: undefined,
}));

const FLAG = 'STOREFRONT_PUBLIC_PAGE_RENDERER_ENABLED';
const SLUG = 'sample-page';
const BLOCK_SPANS = { desktopSpan: 6, mobileSpan: 12 };
const PRODUCT = { ...BLOCK_SPANS, type: 'product', productId: '42' };
const LOOK = { ...BLOCK_SPANS, type: 'look', lookId: '14' };
const NO_INDEX = '<meta name="robots" content="noindex"';

function request(slug = SLUG, locale = 'ko') {
  return { params: Promise.resolve({ locale, slug }), searchParams: Promise.resolve({}) };
}

async function renderPage(slug = SLUG, locale = 'ko') {
  return renderToStaticMarkup(await PublicPage(request(slug, locale)));
}

function textBlock(text: string) {
  return { ...BLOCK_SPANS, type: 'text', runs: [{ text, marks: ['bold'] }] };
}

function group(...children: unknown[]) {
  return { ...BLOCK_SPANS, type: 'group', children };
}

function published(...blocks: unknown[]) {
  return { documentJson: JSON.stringify({ schemaVersion: 1, blocks }) };
}

function publishedV2(...blocks: unknown[]) {
  return { documentJson: JSON.stringify({ schemaVersion: 2, blocks }) };
}

const ASSET_ID = '0f8fad5b-d9cb-469f-a165-70867728950e';
const DECORATIVE = { ...BLOCK_SPANS, type: 'image', assetId: ASSET_ID, decorative: true };
const MEANINGFUL = {
  ...BLOCK_SPANS,
  type: 'image',
  assetId: ASSET_ID,
  decorative: false,
  alt: { ko: '국문 대체 텍스트', en: 'English alternative text' },
};

describe('public page route', () => {
  beforeEach(() => {
    vi.stubEnv(FLAG, 'true');
    serverFetch.mockReset();
    notFound.mockClear();
  });

  afterEach(() => {
    vi.unstubAllEnvs();
  });

  it.each([undefined, '', 'false', 'TRUE', '1'])('keeps the route closed for %s', async (flag) => {
    vi.stubEnv(FLAG, flag);
    await expect(PublicPage(request())).rejects.toThrow('NOT_FOUND');
    expect(serverFetch).not.toHaveBeenCalled();
  });

  it.each(['UPPER', 'two--parts', '../other', 'a'.repeat(81)])(
    'rejects an invalid slug before forwarding %s',
    async (slug) => {
      await expect(PublicPage(request(slug))).rejects.toThrow('NOT_FOUND');
      expect(serverFetch).not.toHaveBeenCalled();
    },
  );

  it('reads only the latest published JSON on each render and keeps the supported blocks in order', async () => {
    serverFetch
      .mockResolvedValueOnce({
        ...published(
          textBlock('게시 본문 하나'),
          { ...textBlock('표시하지 않을 블록'), type: 'future-block' },
          textBlock('게시 본문 둘'),
        ),
        draft: '노출하지 않을 초안',
      })
      .mockResolvedValueOnce(published(textBlock('다시 게시한 본문')));

    const firstMarkup = await renderPage();
    expect(firstMarkup).toContain('<strong>게시 본문 하나</strong>');
    expect(firstMarkup.indexOf('게시 본문 하나')).toBeLessThan(firstMarkup.indexOf('게시 본문 둘'));
    expect(firstMarkup).not.toContain('표시하지 않을 블록');
    expect(firstMarkup).not.toContain('노출하지 않을 초안');

    const nextMarkup = await renderPage();
    expect(nextMarkup).toContain('다시 게시한 본문');
    expect(nextMarkup).not.toContain('게시 본문 하나');

    expect(serverFetch.mock.calls).toEqual([
      [`/api/v1/pages/${SLUG}`, { method: 'GET', cache: 'no-store' }, { anonymous: true }],
      [`/api/v1/pages/${SLUG}`, { method: 'GET', cache: 'no-store' }, { anonymous: true }],
    ]);
  });

  it.each([
    ['ko', ''],
    ['en', '/en'],
  ])('emits only the %s canonical for a renderable document', async (locale, prefix) => {
    serverFetch.mockResolvedValueOnce({
      ...published(group(textBlock('게시 본문'))),
      title: '노출하지 않을 제목',
      description: '노출하지 않을 설명',
      locales: ['ko', 'en'],
    });
    const markup = await renderPage(SLUG, locale);
    expect(markup).toContain(
      `<link rel="canonical" href="http://localhost${prefix}/pages/${SLUG}"`,
    );
    expect(markup).not.toMatch(/hreflang|noindex|노출하지 않을 제목|노출하지 않을 설명/);
  });

  it('emits the configured language host without a locale prefix', async () => {
    localeRouting.hosts.en = 'en.localhost';
    try {
      serverFetch.mockResolvedValueOnce(published(textBlock('Published copy')));
      const markup = await renderPage(SLUG, 'en');
      expect(markup).toContain(`<link rel="canonical" href="https://en.localhost/pages/${SLUG}"`);
      expect(markup).not.toMatch(/hreflang|noindex/);
    } finally {
      delete localeRouting.hosts.en;
    }
  });

  it.each([
    ['empty', published()],
    ['unsupported', published({ ...textBlock('표시하지 않을 블록'), type: 'future-block' })],
    ['malformed', { documentJson: '{' }],
    ['unresolved references', published(group(PRODUCT, LOOK))],
    ['invalid story', published({ ...BLOCK_SPANS, type: 'story', title: { ko: '국문' } })],
    ['invalid detail', published({ ...BLOCK_SPANS, type: 'detail', title: { ko: '국문' } })],
  ])('keeps a published %s document empty and out of the index', async (_, body) => {
    serverFetch.mockImplementation(async (path: string) => {
      if (path === `/api/v1/pages/${SLUG}`) return body;
      throw new ApiError('notFound', 404, 'FIXTURE_MISSING', null);
    });
    const markup = await renderPage();
    expect(markup).toMatch(/<main\b[^>]*><\/main>/);
    expect(markup).toContain(NO_INDEX);
    expect(markup).not.toMatch(/canonical|hreflang/);
    expect(notFound).not.toHaveBeenCalled();
  });

  it('indexes a text-only hero and keeps the page canonical when its title falls back', async () => {
    serverFetch.mockResolvedValueOnce(
      published(group({ ...BLOCK_SPANS, type: 'hero', title: { ko: '국문 기본 제목' } })),
    );
    const markup = await renderPage(SLUG, 'en');

    expect(markup).toMatch(/<h2 lang="ko"[^>]*>국문 기본 제목<\/h2>/);
    expect(markup).toContain(`<link rel="canonical" href="http://localhost/en/pages/${SLUG}"`);
    expect(markup).not.toMatch(/hreflang|noindex/);
    expect(serverFetch).toHaveBeenCalledOnce();
  });

  it('does not index a document with only whitespace in its text runs', async () => {
    serverFetch.mockResolvedValueOnce(published(group(textBlock(' \n '))));
    const markup = await renderPage();
    expect(markup).toContain('data-page-document-grid');
    expect(markup).toContain(NO_INDEX);
    expect(markup).not.toMatch(/canonical|hreflang/);
  });

  it.each(['story', 'detail'])(
    'indexes a nested %s without fetching a display section',
    async (type) => {
      serverFetch.mockResolvedValueOnce(
        published(
          group({
            ...BLOCK_SPANS,
            type,
            title: { ko: '이야기' },
            body: { ko: '국문 본문' },
          }),
        ),
      );
      const markup = await renderPage(SLUG, 'en');

      expect(markup).toMatch(/<h2 lang="ko"[^>]*>이야기<\/h2>/);
      expect(markup).toMatch(/<p lang="ko"[^>]*>국문 본문<\/p>/);
      expect(markup).toContain(`<link rel="canonical" href="http://localhost/en/pages/${SLUG}"`);
      expect(markup).not.toMatch(/hreflang|noindex/);
      expect(serverFetch).toHaveBeenCalledOnce();
    },
  );

  it.each([1, 2])(
    'renders spacers in schema %d without making the page indexable',
    async (version) => {
      const spacer = { ...BLOCK_SPANS, type: 'spacer', size: 'md' };
      const buildResponse = version === 1 ? published : publishedV2;
      serverFetch.mockResolvedValueOnce(buildResponse(group(spacer), spacer));

      const markup = await renderPage();
      expect(markup.match(/data-block-type="spacer"/g)).toHaveLength(2);
      expect(markup).toContain(NO_INDEX);
      expect(markup).not.toMatch(/canonical|hreflang/);
      expect(serverFetch).toHaveBeenCalledOnce();
    },
  );

  it('indexes a reference-only document if a nested reference resolves', async () => {
    serverFetch.mockImplementation(async (path: string) => {
      if (path === `/api/v1/pages/${SLUG}`) return published(group(PRODUCT, group(LOOK)));
      if (path === '/api/v1/looks/14') {
        return { lookId: '14', title: '게시 룩', image: { url: '/images/look.jpg' } };
      }
      throw new ApiError('notFound', 404, 'PRODUCT_001', null);
    });
    const markup = await renderPage();
    expect(markup).toContain('alt="게시 룩"');
    expect(markup).toContain(`<link rel="canonical" href="http://localhost/pages/${SLUG}"`);
    expect(markup).not.toMatch(/hreflang|noindex/);
  });

  it.each([
    ['ko', '국문 대체 텍스트'],
    ['en', 'English alternative text'],
  ])(
    'renders a %s schema 2 image through the same-origin BFF path and indexes it',
    async (locale, alt) => {
      serverFetch.mockResolvedValueOnce(publishedV2(MEANINGFUL));
      const markup = await renderPage(SLUG, locale);
      expect(markup).toContain(`src="/api/v1/pages/${SLUG}/assets/${ASSET_ID}"`);
      expect(markup).toContain(`alt="${alt}"`);
      expect(markup).toContain('loading="eager"');
      expect(markup).toContain('<link rel="canonical"');
      expect(markup).not.toContain(NO_INDEX);
      expect(serverFetch).toHaveBeenCalledOnce();
    },
  );

  it('keeps a document with only decorative images out of the index', async () => {
    serverFetch.mockResolvedValueOnce(publishedV2(group(DECORATIVE), DECORATIVE));
    const markup = await renderPage();
    expect(markup).toContain('alt=""');
    expect(markup).toContain(NO_INDEX);
    expect(markup).not.toMatch(/canonical|hreflang/);
  });

  it('skips an image block in a schema 1 document', async () => {
    serverFetch.mockResolvedValueOnce(published(MEANINGFUL));
    const markup = await renderPage();
    expect(markup).toMatch(/<main\b[^>]*><\/main>/);
    expect(markup).toContain(NO_INDEX);
  });

  it('uses the framework 404 for an unpublished page', async () => {
    serverFetch.mockRejectedValue(new ApiError('notFound', 404, 'PAGE_DOCUMENT_001', null));
    await expect(PublicPage(request())).rejects.toThrow('NOT_FOUND');
  });

  it.each([
    new ApiError('notFound', 404, 'GATEWAY_001', null),
    new ApiError('unavailable', 503, null, null),
  ])('keeps transport failures out of the page-not-found path', async (error) => {
    serverFetch.mockRejectedValue(error);
    await expect(PublicPage(request())).rejects.toBe(error);
    expect(notFound).not.toHaveBeenCalled();
  });

  it('treats a malformed success response as an error', async () => {
    serverFetch.mockResolvedValue({ documentJson: { schemaVersion: 1, blocks: [] } });
    await expect(PublicPage(request())).rejects.toMatchObject({ kind: 'invalidResponse' });
    expect(notFound).not.toHaveBeenCalled();
  });
});

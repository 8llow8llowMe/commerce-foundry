import { ApiError } from '@cf/api-client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { CatalogPageDocumentGrid } from '@/components/page-builder/CatalogPageDocumentGrid';
import PublicPage from './page';

const { serverFetch, notFound } = vi.hoisted(() => ({
  serverFetch: vi.fn(),
  notFound: vi.fn(() => {
    throw new Error('NOT_FOUND');
  }),
}));

vi.mock('@/lib/server-api', () => ({ serverFetch }));
vi.mock('next/navigation', () => ({ notFound, unstable_rethrow: vi.fn() }));

const FLAG = 'STOREFRONT_PUBLIC_PAGE_RENDERER_ENABLED';
const SLUG = 'sample-page';
const EMPTY_DOCUMENT = '{"schemaVersion":1,"blocks":[]}';

function page(slug = SLUG) {
  return PublicPage({
    params: Promise.resolve({ locale: 'ko', slug }),
    searchParams: Promise.resolve({}),
  });
}

function textBlock(text: string) {
  return { type: 'text', desktopSpan: 6, mobileSpan: 12, runs: [{ text, marks: ['bold'] }] };
}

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
    await expect(page()).rejects.toThrow('NOT_FOUND');
    expect(serverFetch).not.toHaveBeenCalled();
  });

  it.each(['UPPER', 'two--parts', '../other', 'a'.repeat(81)])(
    'rejects an invalid slug before forwarding %s',
    async (slug) => {
      await expect(page(slug)).rejects.toThrow('NOT_FOUND');
      expect(serverFetch).not.toHaveBeenCalled();
    },
  );

  it('reads only the latest published JSON on each render and keeps the supported blocks in order', async () => {
    const first = JSON.stringify({
      schemaVersion: 1,
      blocks: [
        textBlock('게시 본문 하나'),
        { ...textBlock('표시하지 않을 블록'), type: 'future-block' },
        textBlock('게시 본문 둘'),
      ],
    });
    const next = JSON.stringify({ schemaVersion: 1, blocks: [textBlock('다시 게시한 본문')] });
    serverFetch
      .mockResolvedValueOnce({ documentJson: first, draft: '노출하지 않을 초안' })
      .mockResolvedValueOnce({ documentJson: next });

    const firstPage = await page();
    expect(firstPage.props.children.type).toBe(CatalogPageDocumentGrid);
    expect(firstPage.props.children.props.documentJson).toBe(first);
    const firstMarkup = renderToStaticMarkup(
      await CatalogPageDocumentGrid(firstPage.props.children.props),
    );
    expect(firstMarkup).toContain('<strong>게시 본문 하나</strong>');
    expect(firstMarkup.indexOf('게시 본문 하나')).toBeLessThan(firstMarkup.indexOf('게시 본문 둘'));
    expect(firstMarkup).not.toContain('표시하지 않을 블록');
    expect(firstMarkup).not.toContain('노출하지 않을 초안');

    const nextPage = await page();
    const nextMarkup = renderToStaticMarkup(
      await CatalogPageDocumentGrid(nextPage.props.children.props),
    );
    expect(nextMarkup).toContain('다시 게시한 본문');
    expect(nextMarkup).not.toContain('게시 본문 하나');

    expect(serverFetch.mock.calls).toEqual([
      [`/api/v1/pages/${SLUG}`, { method: 'GET', cache: 'no-store' }, { anonymous: true }],
      [`/api/v1/pages/${SLUG}`, { method: 'GET', cache: 'no-store' }, { anonymous: true }],
    ]);
  });

  it('keeps a published empty document distinct from an unpublished page', async () => {
    serverFetch.mockResolvedValueOnce({ documentJson: EMPTY_DOCUMENT });
    const published = await page();
    expect(published.type).toBe('main');
    expect(
      renderToStaticMarkup(await CatalogPageDocumentGrid(published.props.children.props)),
    ).toBe('');
    expect(notFound).not.toHaveBeenCalled();

    serverFetch.mockRejectedValueOnce(new ApiError('notFound', 404, 'PAGE_DOCUMENT_001', null));
    await expect(page()).rejects.toThrow('NOT_FOUND');
  });

  it.each([
    new ApiError('notFound', 404, 'GATEWAY_001', null),
    new ApiError('unavailable', 503, null, null),
  ])('keeps transport failures out of the page-not-found path', async (error) => {
    serverFetch.mockRejectedValueOnce(error);
    await expect(page()).rejects.toBe(error);
    expect(notFound).not.toHaveBeenCalled();
  });

  it('treats a malformed success response as an error', async () => {
    serverFetch.mockResolvedValueOnce({ documentJson: { schemaVersion: 1, blocks: [] } });
    await expect(page()).rejects.toMatchObject({ kind: 'invalidResponse' });
    expect(notFound).not.toHaveBeenCalled();
  });
});

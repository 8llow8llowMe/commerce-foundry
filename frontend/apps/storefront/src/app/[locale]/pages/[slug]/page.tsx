import { ApiError } from '@cf/api-client';
import { notFound } from 'next/navigation';
import { loadCatalogReferences } from '@/components/page-builder/catalog-page-document-references';
import {
  readPageDocumentBlocks,
  type PageDocumentBlock,
} from '@/components/page-builder/page-document-grid';
import { PageDocumentBlocksGrid } from '@/components/page-builder/PageDocumentGrid';
import { isFlagOn, siteUrl } from '@/lib/env';
import { hasLocale, localeRouting } from '@/lib/i18n/config';
import { localeUrl } from '@/lib/i18n/routing';
import { serverFetch } from '@/lib/server-api';

const SLUG_PATTERN = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;

async function loadPublishedDocument(slug: string): Promise<string> {
  let body: unknown;
  try {
    body = await serverFetch<unknown>(
      `/api/v1/pages/${slug}`,
      { method: 'GET', cache: 'no-store' },
      { anonymous: true },
    );
  } catch (error) {
    if (error instanceof ApiError && error.status === 404 && error.code === 'PAGE_DOCUMENT_001') {
      notFound();
    }
    throw error;
  }

  if (
    !body ||
    typeof body !== 'object' ||
    !('documentJson' in body) ||
    typeof body.documentJson !== 'string'
  ) {
    throw new ApiError('invalidResponse', 200, null, null);
  }
  return body.documentJson;
}

// 공백만 있는 텍스트도 본문에 그리지만 색인 가능한 콘텐츠로 보지 않는다.
function hasIndexableContent(
  blocks: PageDocumentBlock[],
  references: Awaited<ReturnType<typeof loadCatalogReferences>>,
): boolean {
  return blocks.some((block) => {
    switch (block.type) {
      case 'group':
        return hasIndexableContent(block.children, references);
      case 'text':
        return block.runs.some(({ text }) => text.trim() !== '');
      case 'product':
        return references.productsById.get(block.productId)?.productId === block.productId;
      case 'look':
        return references.looksById.has(block.lookId);
    }
  });
}

export default async function PublicPage({ params }: PageProps<'/[locale]/pages/[slug]'>) {
  const { locale, slug } = await params;
  if (
    !isFlagOn(process.env.STOREFRONT_PUBLIC_PAGE_RENDERER_ENABLED) ||
    !hasLocale(locale) ||
    slug.length > 80 ||
    !SLUG_PATTERN.test(slug)
  ) {
    notFound();
  }

  const blocks = readPageDocumentBlocks(await loadPublishedDocument(slug));
  const references = await loadCatalogReferences(blocks);
  // 공개 응답은 공통 문서만 제공한다. 언어별 게시본을 확인할 수 없어 hreflang을 생략한다.
  return (
    <>
      {hasIndexableContent(blocks, references) ? (
        <link rel="canonical" href={localeUrl(localeRouting, locale, `/pages/${slug}`, siteUrl)} />
      ) : (
        <meta name="robots" content="noindex" />
      )}
      <main className="mx-auto w-full max-w-screen-2xl px-4 py-12 sm:px-6">
        <PageDocumentBlocksGrid blocks={blocks} {...references} />
      </main>
    </>
  );
}

import { ApiError } from '@cf/api-client';
import { notFound } from 'next/navigation';
import { CatalogPageDocumentGrid } from '@/components/page-builder/CatalogPageDocumentGrid';
import { isFlagOn } from '@/lib/env';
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

export default async function PublicPage({ params }: PageProps<'/[locale]/pages/[slug]'>) {
  const { slug } = await params;
  if (
    !isFlagOn(process.env.STOREFRONT_PUBLIC_PAGE_RENDERER_ENABLED) ||
    slug.length > 80 ||
    !SLUG_PATTERN.test(slug)
  ) {
    notFound();
  }

  const documentJson = await loadPublishedDocument(slug);
  return (
    <main className="mx-auto w-full max-w-screen-2xl px-4 py-12 sm:px-6">
      <CatalogPageDocumentGrid documentJson={documentJson} />
    </main>
  );
}

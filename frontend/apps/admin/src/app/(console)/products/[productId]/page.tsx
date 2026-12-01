import type { Metadata } from 'next';
import { notFound } from 'next/navigation';
import { AccessNotice } from '@/components/AccessNotice';
import { ProductDetailView } from '@/components/product/ProductDetailView';
import { RefreshButton } from '@/components/product/RefreshButton';
import { SanitizedNotice } from '@/components/product/SanitizedNotice';
import { LOAD_FAILED } from '@/lib/api-errors';
import { CATEGORIES_PATH, type CategoryTree } from '@/lib/category/types';
import { SANITIZED_BLOCKS } from '@/lib/product/content-blocks';
import { SANITIZED_PARAM } from '@/lib/product/create';
import { loadProductDetail } from '@/lib/product/detail';
import { storefrontProductLink } from '@/lib/product/storefront-link';
import { serverFetch } from '@/lib/server-api';

export const metadata: Metadata = { title: '상품 상세' };

/**
 * 어드민 상품 상세(#418). 숨긴 상품도 보인다. 쓰기는 기본 정보 수정(`edit/`)과 맨 아래 판매 중지 · 삭제(#29)다.
 * 서버 컴포넌트에서 읽는다 — 상세 설명 HTML 을 서버에서 정제해 넣어야 해서다(`frontend/docs/conventions.md` §2).
 * 등록 · 수정 직후 서버가 상세 설명을 정리했으면(`?sanitized=1`, #29) · 상세 콘텐츠 본문을 정리했으면(`?sanitized=blocks`, #826) 한 번 알린다.
 */
export default async function ProductDetailPage({
  params,
  searchParams,
}: PageProps<'/products/[productId]'>) {
  const { productId } = await params;
  const flag = (await searchParams)[SANITIZED_PARAM];
  const sanitized = flag === '1' ? 'description' : flag === SANITIZED_BLOCKS ? 'blocks' : null;
  const [loaded, categories] = await Promise.all([
    loadProductDetail(productId, serverFetch),
    // 카테고리 이름은 곁가지다 — 못 읽어도 상세는 보인다(화면이 안내한다)
    serverFetch<CategoryTree>(CATEGORIES_PATH).then(
      (tree) => tree.categories,
      () => null,
    ),
  ]);

  if (loaded.kind === 'notFound') notFound();
  if (loaded.kind === 'denied') return <AccessNotice denied={loaded.denied} />;
  if (loaded.kind === 'failed') {
    return (
      <div role="alert" className="flex items-center gap-4">
        <p className="text-sm text-danger">{LOAD_FAILED}</p>
        <RefreshButton>다시 불러오기</RefreshButton>
      </div>
    );
  }
  const detail = (
    <ProductDetailView
      product={loaded.product}
      categories={categories}
      customerLink={storefrontProductLink(loaded.product, process.env.STOREFRONT_ORIGIN)}
    />
  );
  if (sanitized === null) return detail;
  return (
    <div className="flex flex-col gap-6">
      <SanitizedNotice kind={sanitized} />
      {detail}
    </div>
  );
}

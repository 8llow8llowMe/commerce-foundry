import type { Metadata } from 'next';
import { notFound } from 'next/navigation';
import { AccessNotice } from '@/components/AccessNotice';
import { RefreshButton } from '@/components/product/RefreshButton';
import {
  ApplyTargetUnavailable,
  ApplyUnavailable,
} from '@/components/product-draft/ApplyUnavailable';
import { ProductDraftApplyToProductFlow } from '@/components/product-draft/ProductDraftApplyToProductFlow';
import { LOAD_FAILED } from '@/lib/api-errors';
import { toApplyDraft } from '@/lib/product-draft/apply';
import { applyToProductFlowKey, toApplyTarget } from '@/lib/product-draft/apply-to-product';
import { canApply, loadDraftCategoryName, loadProductDraft } from '@/lib/product-draft/detail';
import { APPLY_TO_PRODUCT_GONE } from '@/lib/product-draft/errors';
import { loadProductDetail } from '@/lib/product/detail';
import { VERSION_MISSING } from '@/lib/product/update';
import { serverFetch } from '@/lib/server-api';

export const metadata: Metadata = { title: 'AI 초안을 기존 상품에 적용' };

const loadFailed = (
  <div role="alert" className="flex items-center gap-4">
    <p className="text-sm text-danger">{LOAD_FAILED}</p>
    <RefreshButton>다시 불러오기</RefreshButton>
  </div>
);

/**
 * AI 초안을 기존 상품에 적용(#360 PR2 · BE #797) ② 검토 · ③ 확인. 서버에서 초안과 고른 상품 상세를 읽어 상품의 `version` 과
 * 지금 상품명 · 요약 · 상세 설명을 흐름에 넘긴다(만든 회원 아이디 같은 값은 넘기지 않는다). 상품이 없거나 삭제됐거나 수정 기준 버전이 없으면
 * 다른 상품을 고르게 안내한다. 흐름은 초안 · 회차 · 상품 key 로 마운트한다.
 */
export default async function ProductDraftApplyToProductPage({
  params,
}: PageProps<'/products/drafts/[draftId]/apply-to-product/[productId]'>) {
  const { draftId, productId } = await params;
  const [loaded, product] = await Promise.all([
    loadProductDraft(draftId, serverFetch),
    loadProductDetail(productId, serverFetch),
  ]);

  if (loaded.kind === 'notFound') notFound();
  if (loaded.kind === 'denied') return <AccessNotice denied={loaded.denied} />;
  if (loaded.kind === 'failed') return loadFailed;
  const draft = toApplyDraft(loaded.draft);
  if (!canApply(draft.status)) {
    return (
      <ApplyUnavailable
        draftId={draft.draftId}
        status={draft.status}
        appliedProductId={loaded.draft.appliedProductId}
        mode="existing"
      />
    );
  }

  if (product.kind === 'denied') return <AccessNotice denied={product.denied} />;
  if (product.kind === 'failed') return loadFailed;
  if (product.kind === 'notFound') {
    return <ApplyTargetUnavailable draftId={draft.draftId} message={APPLY_TO_PRODUCT_GONE} />;
  }
  const target = toApplyTarget(product.product);
  if (target === null) {
    return <ApplyTargetUnavailable draftId={draft.draftId} message={VERSION_MISSING} />;
  }

  const categoryName = await loadDraftCategoryName(draft.facts, serverFetch);
  return (
    <ProductDraftApplyToProductFlow
      key={applyToProductFlowKey(draft, target.productId)}
      draft={draft}
      categoryName={categoryName}
      target={target}
    />
  );
}

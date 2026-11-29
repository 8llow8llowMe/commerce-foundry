import type { Metadata } from 'next';
import Link from 'next/link';
import { notFound } from 'next/navigation';
import { AccessNotice } from '@/components/AccessNotice';
import { ProductPicker } from '@/components/product/ProductPicker';
import { RefreshButton } from '@/components/product/RefreshButton';
import { ApplyUnavailable } from '@/components/product-draft/ApplyUnavailable';
import { ApplyToProductStepList } from '@/components/product-draft/ProductDraftApplyToProductSteps';
import { LOAD_FAILED } from '@/lib/api-errors';
import { applyToProductHref } from '@/lib/product-draft/apply-to-product';
import { canApply, loadProductDraft } from '@/lib/product-draft/detail';
import { productDraftHref } from '@/lib/product-draft/form';
import { serverFetch } from '@/lib/server-api';

export const metadata: Metadata = { title: 'AI 초안을 기존 상품에 적용' };

/**
 * AI 초안을 기존 상품에 적용(#360 PR2 · BE #797) ① 상품 고르기. 초안이 검토 대기(`READY`)일 때만 상품 목록(`ProductPicker`)을 보이고,
 * 고르면 `.../apply-to-product/{productId}` 로 간다(숨긴 상품도 고를 수 있다). 그 밖의 상태는 새 상품 적용과 같은 안내다.
 */
export default async function ProductDraftApplyToProductPickPage({
  params,
}: PageProps<'/products/drafts/[draftId]/apply-to-product'>) {
  const { draftId } = await params;
  const loaded = await loadProductDraft(draftId, serverFetch);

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
  const { draft } = loaded;
  if (!canApply(draft.status)) {
    return (
      <ApplyUnavailable
        draftId={draft.draftId}
        status={draft.status}
        appliedProductId={draft.appliedProductId}
        mode="existing"
      />
    );
  }
  return (
    <ProductPicker
      title="AI 초안을 기존 상품에 적용"
      description="초안 문구를 넣을 상품을 고르세요. 국문 상품명 · 요약 · 상세 설명만 바뀌고 가격 · 재고 · 옵션 · 이미지는 그대로입니다."
      basePath={applyToProductHref(draft.draftId)}
      actions={
        <div className="flex flex-col gap-2">
          <ApplyToProductStepList current="pick" />
          <Link
            href={productDraftHref(draft.draftId)}
            className="w-fit text-sm text-muted-fg underline-offset-4 hover:underline"
          >
            ← AI 상품 초안
          </Link>
        </div>
      }
    />
  );
}

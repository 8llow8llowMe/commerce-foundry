import type { Metadata } from 'next';
import { notFound } from 'next/navigation';
import { AccessNotice } from '@/components/AccessNotice';
import { RefreshButton } from '@/components/product/RefreshButton';
import { ApplyUnavailable } from '@/components/product-draft/ApplyUnavailable';
import { ProductDraftApplyFlow } from '@/components/product-draft/ProductDraftApplyFlow';
import { LOAD_FAILED } from '@/lib/api-errors';
import { applyFlowKey, toApplyDraft } from '@/lib/product-draft/apply';
import { canApply, loadDraftCategoryName, loadProductDraft } from '@/lib/product-draft/detail';
import { serverFetch } from '@/lib/server-api';

export const metadata: Metadata = { title: 'AI 초안으로 상품 등록' };

/**
 * AI 초안으로 상품 등록(#360 PR1 · BE #359 C2). 서버 컴포넌트에서 초안을 읽고, 검토 대기(`READY`)만 단계 화면을 그린다 —
 * 그 밖(만료 · 적용됨 · 거절 · 생성 전)은 상태 안내와 초안 화면으로 돌아가는 링크다(적용됨은 적용한 상품 링크도 — 새로 만든 상품이거나 덮어쓴 기존 상품). 클라이언트로는 회원 아이디 같은 값을 뺀 초안만 넘긴다.
 * 흐름은 초안 · 회차 key 로 마운트한다 — 다른 탭에서 다시 만들어 회차가 바뀐 뒤 화면을 다시 읽으면 옛 회차 입력을 버리고 새로 시작한다.
 */
export default async function ProductDraftApplyPage({
  params,
}: PageProps<'/products/drafts/[draftId]/apply'>) {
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
  const draft = toApplyDraft(loaded.draft);
  if (!canApply(draft.status)) {
    return (
      <ApplyUnavailable
        draftId={draft.draftId}
        status={draft.status}
        appliedProductId={loaded.draft.appliedProductId}
      />
    );
  }
  const categoryName = await loadDraftCategoryName(draft.facts, serverFetch);
  return (
    <ProductDraftApplyFlow key={applyFlowKey(draft)} draft={draft} categoryName={categoryName} />
  );
}

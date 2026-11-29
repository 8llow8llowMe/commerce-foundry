import Link from 'next/link';
import { applyToProductHref } from '@/lib/product-draft/apply-to-product';
import { appliedProductHref, type CodeNameDescription } from '@/lib/product-draft/detail';
import { productDraftHref } from '@/lib/product-draft/form';

// AI 초안 적용 화면(#360 — 새 상품 등록 · 기존 상품 적용)에서 검토 대기(`READY`)가 아닌 초안 · 쓸 수 없는 대상 상품의 안내.
// 서버 페이지가 그린다(클라이언트 상태 없음).

/** 어느 적용 화면인가 — 새 상품 등록(`create`, PR1) · 기존 상품 적용(`existing`, PR2) */
export type ApplyMode = 'create' | 'existing';

const VERB: Record<ApplyMode, string> = { create: '상품으로 등록', existing: '상품에 적용' };

/**
 * 적용할 수 없는 상태 안내 — 상태 이름은 서버 운영자 문구(`name` · `description`)다.
 * 적용됨은 새 상품 · 기존 상품 어느 쪽이었는지 모르므로(`appliedProductId` 는 만든 상품이거나 덮어쓴 상품) "적용한 상품" 이라고 쓴다.
 */
export function unavailableNote(status: CodeNameDescription, mode: ApplyMode = 'create'): string {
  switch (status.code) {
    case 'APPLIED':
      return '이미 상품에 적용한 초안입니다. 적용한 상품에서 이어서 고칠 수 있습니다.';
    case 'EXPIRED':
      return '보관 기간이 지난 초안입니다. 새 초안을 요청해 주세요.';
    case 'REJECTED':
      return `거절한 초안은 ${VERB[mode]}할 수 없습니다.`;
    default:
      return `검토 대기 상태가 되면 ${VERB[mode]}할 수 있습니다. 초안 화면에서 진행 상태를 확인해 주세요.`;
  }
}

/**
 * 상태 안내와 초안 화면 링크. 적용됨(`APPLIED`)이고 적용한 상품 아이디가 있으면 그 상품 링크를 먼저 둔다 —
 * 아이디는 링크 주소에만 쓰고 글자로 보이지 않는다(#305).
 */
export function ApplyUnavailable({
  draftId,
  status,
  appliedProductId,
  mode = 'create',
}: {
  draftId: string;
  status: CodeNameDescription;
  appliedProductId: string | null;
  mode?: ApplyMode;
}) {
  const productHref = status.code === 'APPLIED' ? appliedProductHref({ appliedProductId }) : null;
  return (
    <div role="status" className="flex max-w-xl flex-col gap-3 rounded-md bg-muted px-5 py-6">
      <p className="font-medium">지금은 {VERB[mode]}할 수 없는 초안입니다.</p>
      <p className="text-sm">
        현재 상태: <span className="font-medium">{status.name}</span>
      </p>
      <p className="text-sm text-muted-fg">{unavailableNote(status, mode)}</p>
      <div className="flex flex-wrap gap-4">
        {productHref && (
          <Link href={productHref} className="text-sm text-fg underline underline-offset-4">
            적용한 상품 보기
          </Link>
        )}
        <Link
          href={productDraftHref(draftId)}
          className="text-sm text-fg underline underline-offset-4"
        >
          초안 화면으로 돌아가기
        </Link>
      </div>
    </div>
  );
}

/** 기존 상품 적용에서 고른 상품을 쓸 수 없을 때(없음 · 삭제 · 수정 기준 버전 없음) — 다른 상품을 고르게 한다 */
export function ApplyTargetUnavailable({ draftId, message }: { draftId: string; message: string }) {
  return (
    <div role="status" className="flex max-w-xl flex-col gap-3 rounded-md bg-muted px-5 py-6">
      <p className="font-medium">고른 상품에는 적용할 수 없습니다.</p>
      <p className="text-sm text-muted-fg">{message}</p>
      <div className="flex flex-wrap gap-4">
        <Link
          href={applyToProductHref(draftId)}
          className="text-sm text-fg underline underline-offset-4"
        >
          다른 상품 고르기
        </Link>
        <Link
          href={productDraftHref(draftId)}
          className="text-sm text-fg underline underline-offset-4"
        >
          초안 화면으로 돌아가기
        </Link>
      </div>
    </div>
  );
}

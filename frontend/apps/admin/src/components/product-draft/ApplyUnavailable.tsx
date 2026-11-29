import Link from 'next/link';
import { appliedProductHref, type CodeNameDescription } from '@/lib/product-draft/detail';
import { productDraftHref } from '@/lib/product-draft/form';

// AI 초안 적용 화면(#360)에서 검토 대기(`READY`)가 아닌 초안의 안내. 서버 페이지가 그린다(클라이언트 상태 없음).

/** 적용할 수 없는 상태 안내 — 상태 이름은 서버 운영자 문구(`name` · `description`)다 */
export function unavailableNote(status: CodeNameDescription): string {
  switch (status.code) {
    case 'APPLIED':
      return '이미 상품으로 등록한 초안입니다. 만든 상품에서 이어서 고칠 수 있습니다.';
    case 'EXPIRED':
      return '보관 기간이 지난 초안입니다. 새 초안을 요청해 주세요.';
    case 'REJECTED':
      return '거절한 초안은 상품으로 등록할 수 없습니다.';
    default:
      return '검토 대기 상태가 되면 상품으로 등록할 수 있습니다. 초안 화면에서 진행 상태를 확인해 주세요.';
  }
}

/**
 * 상태 안내와 초안 화면 링크. 적용됨(`APPLIED`)이고 만든 상품 아이디가 있으면 그 상품 링크를 먼저 둔다 —
 * 아이디는 링크 주소에만 쓰고 글자로 보이지 않는다(#305).
 */
export function ApplyUnavailable({
  draftId,
  status,
  appliedProductId,
}: {
  draftId: string;
  status: CodeNameDescription;
  appliedProductId: string | null;
}) {
  const productHref = status.code === 'APPLIED' ? appliedProductHref({ appliedProductId }) : null;
  return (
    <div role="status" className="flex max-w-xl flex-col gap-3 rounded-md bg-muted px-5 py-6">
      <p className="font-medium">지금은 상품으로 등록할 수 없는 초안입니다.</p>
      <p className="text-sm">
        현재 상태: <span className="font-medium">{status.name}</span>
      </p>
      <p className="text-sm text-muted-fg">{unavailableNote(status)}</p>
      <div className="flex flex-wrap gap-4">
        {productHref && (
          <Link href={productHref} className="text-sm text-fg underline underline-offset-4">
            만든 상품 보기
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

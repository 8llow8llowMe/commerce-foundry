import Link from 'next/link';
import { pickingHref } from '@/lib/picking/types';
import { HOLDINGS_FAILED, NO_OPEN_HOLDING } from '@/lib/picking/workbench';

/** 담긴 묶음 조회(#742) 한 주문의 결과 — 읽는 중 · 실패 · 담긴 열린 묶음 ID(없으면 null) */
export type HeldBatch =
  { kind: 'loading' } | { kind: 'failed' } | { kind: 'ok'; batchId: string | null };

/**
 * 주문이 지금 담긴 열린 묶음으로 가는 링크. 담긴 묶음이 없으면(그사이 닫힘 · 상태로 빠져 담긴 적 없음 · 없는 주문) 빈 링크 대신 주문 상태를 확인하라고만 알린다 — 다시 만들 수 있다고 단정하지 않는다.
 * 조회에 실패하면 링크 없이 사유만 남긴다(부르는 쪽이 사유를 이미 보인다).
 */
export function HeldBatchLink({ held }: { held: HeldBatch }) {
  if (held.kind === 'loading') return <span className="text-muted-fg">담긴 묶음 확인 중…</span>;
  if (held.kind === 'failed') return <span className="text-muted-fg">{HOLDINGS_FAILED}</span>;
  if (held.batchId === null) return <span className="text-muted-fg">{NO_OPEN_HOLDING}</span>;
  return (
    <Link href={pickingHref(held.batchId)} className="text-fg underline underline-offset-4">
      담긴 묶음 보기(출고 묶음 {held.batchId})
    </Link>
  );
}

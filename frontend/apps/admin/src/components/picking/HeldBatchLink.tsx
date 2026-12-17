import { Button } from '@cf/ui';
import Link from 'next/link';
import { pickingHref } from '@/lib/picking/types';
import {
  HOLDINGS_FAILED,
  HOLDINGS_RETRY,
  HOLDINGS_SESSION_EXPIRED,
  NO_OPEN_HOLDING,
} from '@/lib/picking/workbench';

/** 담긴 묶음 조회(#742) 한 주문의 결과 — 읽는 중 · 실패(401 이면 `expired`) · 담긴 열린 묶음 ID(없으면 null) */
export type HeldBatch =
  | { kind: 'loading' }
  | { kind: 'failed'; expired?: boolean }
  | { kind: 'ok'; batchId: string | null };

/**
 * 주문이 지금 담긴 열린 묶음으로 가는 링크. 담긴 묶음이 없으면(그사이 닫힘 · 상태로 빠져 담긴 적 없음 · 없는 주문) 빈 링크 대신 주문 상태를 확인하라고만 알린다 — 다시 만들 수 있다고 단정하지 않는다.
 * 조회에 실패하면 링크 없이 사유만 남기고(부르는 쪽이 사유를 이미 보인다), `onRetry` 가 있으면 담긴 묶음 조회만 다시 하는 "다시 확인" 을 둔다.
 * 세션 만료(401)면 다시 로그인한 뒤 누르라고 알린다.
 */
export function HeldBatchLink({ held, onRetry }: { held: HeldBatch; onRetry?: () => void }) {
  if (held.kind === 'loading') return <span className="text-muted-fg">담긴 묶음 확인 중…</span>;
  if (held.kind === 'failed')
    return (
      <>
        <span className="text-muted-fg">
          {held.expired ? HOLDINGS_SESSION_EXPIRED : HOLDINGS_FAILED}
        </span>
        {onRetry && (
          <Button type="button" variant="secondary" className="ml-2 h-8 px-3" onClick={onRetry}>
            {HOLDINGS_RETRY}
          </Button>
        )}
      </>
    );
  if (held.batchId === null) return <span className="text-muted-fg">{NO_OPEN_HOLDING}</span>;
  return (
    <Link href={pickingHref(held.batchId)} className="text-fg underline underline-offset-4">
      담긴 묶음 보기(출고 묶음 {held.batchId})
    </Link>
  );
}

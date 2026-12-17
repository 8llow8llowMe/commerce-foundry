import type { PickingBatch } from '@/lib/picking/types';
import { displacedNotice } from '@/lib/picking/workbench';

/**
 * 열린 묶음에 밀린 주문(`holding=false`, #742)이 있으면 피킹 목록 위에 보이는 한 줄.
 * 합계 · 피킹 목록은 서버 값 그대로 두고(다시 계산하지 않는다) 그 수량이 들어 있다는 것만 알린다. 인쇄에도 남긴다.
 */
export function DisplacedOrdersNote({ batch }: { batch: PickingBatch }) {
  const notice = displacedNotice(batch);
  if (!notice) return null;
  return <p className="rounded-md border border-border px-3 py-2 text-sm">{notice}</p>;
}

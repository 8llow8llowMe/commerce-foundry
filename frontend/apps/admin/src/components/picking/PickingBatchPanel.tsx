'use client';

import { apiFetch } from '@cf/api-client';
import { Button, FieldError } from '@cf/ui';
import { useRouter } from 'next/navigation';
import { useId, useRef, useState } from 'react';
import type { AccessDenied } from '@/lib/api-errors';
import type { OrderListItem } from '@/lib/order/types';
import {
  BATCH_ORDER_MAX,
  PICKING_BATCHES_PATH,
  pickingHoldingsPath,
  pickingHref,
  type PickingBatch,
  type PickingHoldings,
} from '@/lib/picking/types';
import { createFailure } from '@/lib/picking/workbench';
import { HeldBatchLink, type HeldBatch } from './HeldBatchLink';

/** 409 `DELIVERY_041` 뒤 담긴 묶음 조회 — 주문별 담긴 열린 묶음, 또는 조회 실패 */
type HeldOrders = { kind: 'ok'; rows: { orderId: string; held: HeldBatch }[] } | { kind: 'failed' };

/**
 * 고른 주문으로 출고 묶음을 만들고 작업대로 간다(#364, `POST .../picking-batches`).
 * 담을 수 있는지(상품 준비중 · 국내 · 일반 주문)는 서버가 정하고, 빠진 주문과 이유는 작업대에서 보인다.
 * 한 주문은 열린 묶음 하나에만 담긴다(#742) — 다시 만들면 이미 담긴 주문은 "다른 출고 묶음에 있음" 으로 빠지고, 모두 담겼으면 409 `DELIVERY_041` 이라
 * 담긴 묶음 조회로 주문별 링크를 보인다. 멱등 키가 없는 쓰기라 보내는 중 두 번째 클릭은 막고, 결과를 모르는 실패는 자동으로 다시 보내지 않는다.
 */
export function PickingBatchPanel({
  selected,
  onDenied,
}: {
  selected: OrderListItem[];
  onDenied: (denied: AccessDenied) => void;
}) {
  const id = useId();
  const router = useRouter();
  const [sending, setSending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [held, setHeld] = useState<HeldOrders | null>(null);
  const inFlight = useRef(false);
  const tooMany = selected.length > BATCH_ORDER_MAX;

  const create = async () => {
    if (inFlight.current || selected.length === 0 || tooMany) return;
    inFlight.current = true;
    setSending(true);
    setError(null);
    setHeld(null);
    const orderIds = selected.map((order) => order.orderId);
    try {
      const batch = await apiFetch<PickingBatch>(PICKING_BATCHES_PATH, {
        method: 'POST',
        json: { orderIds },
      });
      router.push(pickingHref(batch.batchId));
      // 이동하는 동안 버튼을 막아 둔다 — 화면이 바뀌기 전 다시 눌러 같은 요청을 또 보내지 않게
      return;
    } catch (cause) {
      const failure = createFailure(cause);
      if (failure.kind === 'access') onDenied(failure.denied);
      else if (failure.kind === 'heldElsewhere') {
        setError(failure.message);
        setHeld(await heldOrdersOf(orderIds));
      } else if (failure.kind === 'message' || failure.kind === 'reload') setError(failure.message);
    }
    inFlight.current = false;
    setSending(false);
  };

  return (
    <section
      aria-labelledby={`${id}-title`}
      data-tour="order-picking"
      className="flex flex-col gap-3 rounded-md border border-border p-4"
    >
      <div className="flex flex-col gap-1">
        <h2 id={`${id}-title`} className="font-medium">
          피킹 · 포장 검수
        </h2>
        <p className="text-sm text-muted-fg">
          {selected.length > 0
            ? `고른 주문 ${selected.length}건으로 출고 묶음을 만듭니다.`
            : '표에서 출고할 주문을 고르면 출고 묶음을 만들 수 있습니다.'}{' '}
          한 번에 {BATCH_ORDER_MAX}건까지 담고, 상품 준비중인 국내 일반 주문만 담깁니다. 이미 다른
          출고 묶음에 담긴 주문은 빠집니다. 빠진 주문은 작업대에 이유와 담긴 묶음이 보입니다.
        </p>
      </div>
      <div>
        <Button
          onClick={() => void create()}
          disabled={sending || selected.length === 0 || tooMany}
        >
          {sending ? '만드는 중…' : '출고 묶음 만들기'}
        </Button>
      </div>
      <FieldError
        messages={[
          ...(tooMany ? [`출고 묶음에는 ${BATCH_ORDER_MAX}건까지 담을 수 있습니다.`] : []),
          ...(error ? [error] : []),
        ]}
      />
      {held?.kind === 'ok' && (
        <ul className="flex flex-col gap-1 text-sm">
          {held.rows.map((row) => (
            <li key={row.orderId}>
              주문 {row.orderId} — <HeldBatchLink held={row.held} />
            </li>
          ))}
        </ul>
      )}
      {held?.kind === 'failed' && <HeldBatchLink held={held} />}
    </section>
  );
}

/** 생성 409 `DELIVERY_041` 뒤 고른 주문(1~20건)이 담긴 열린 묶음을 한 번에 읽는다. 실패하면 링크 없이 안내만 */
async function heldOrdersOf(orderIds: readonly string[]): Promise<HeldOrders> {
  try {
    const response = await apiFetch<PickingHoldings>(pickingHoldingsPath(orderIds), {
      cache: 'no-store',
    });
    return {
      kind: 'ok',
      rows: response.holdings.map((holding) => ({
        orderId: holding.orderId,
        held: { kind: 'ok', batchId: holding.batchId },
      })),
    };
  } catch {
    return { kind: 'failed' };
  }
}

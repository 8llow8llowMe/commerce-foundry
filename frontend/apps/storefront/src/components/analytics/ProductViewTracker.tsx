'use client';

import { useEffect, useRef } from 'react';
import { isConsentGranted } from '@/lib/analytics/consent';
import {
  browserSendDeps,
  flushProductView,
  isProductId,
  scheduleIdle,
  sendAnalyticsEvent,
  slotFor,
  type ViewSlot,
} from '@/lib/analytics/product-view';
import { useConsentState } from './use-consent';

/**
 * 상품 상세 조회를 한 번 보낸다(#227). 그리는 것은 없다.
 * - 동의(`granted`)일 때만, 화면이 그려진 뒤 한가할 때 보낸다. 보내기 직전에 동의를 다시 읽어 철회하면 보내지 않는다.
 * - 같은 상품의 다시 렌더 · StrictMode effect 이중 실행은 ref 의 같은 칸(같은 UUID)을 써서 한 번만 나간다. 다른 상품으로 가면 새 칸이다.
 * - 이 화면에서 처음 동의하면 그 조회를 그때 보낸다(동의 뒤 수집). 한가해지기 전에 화면을 떠나면 보내지 않는다.
 */
export function ProductViewTracker({ productId }: { productId: string }) {
  const consent = useConsentState()?.consent ?? null;
  const slot = useRef<ViewSlot | null>(null);

  useEffect(() => {
    if (consent !== 'granted' || !isProductId(productId)) return;
    const current = slotFor(slot.current, productId);
    slot.current = current;
    if (current.sent) return;
    return scheduleIdle(() => {
      flushProductView(
        current,
        () => isConsentGranted(),
        (body) => sendAnalyticsEvent(body, browserSendDeps()),
      );
    });
  }, [consent, productId]);

  return null;
}

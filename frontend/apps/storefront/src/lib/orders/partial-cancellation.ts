import { ApiError, type Money } from '@cf/api-client';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import {
  orderDetailPath,
  type CancelReason,
  type OrderDetail,
  type OrderDetailLine,
  type OrderStatus,
} from './history';

/** 고객 일부 취소(결제 후 · 출고 전) 계약. backend/docs/api-design-guide.md §2-17 */
export const partialCancellationPath = (orderId: string) =>
  `${orderDetailPath(orderId)}/partial-cancellations`;
export const partialCancellationQuotePath = (orderId: string) =>
  `${partialCancellationPath(orderId)}/quotes`;

type PartialCancellationItem = { orderItemId: string; quantity: number };
export type PartialCancellationSelection = { items: PartialCancellationItem[] };

type PartialCancellationRefund = {
  itemsAmount: Money;
  shippingFeeRefund: Money;
  shippingFeeRecharge: Money;
  refundAmount: Money;
};

export type PartialCancellationQuote = PartialCancellationSelection & {
  orderId: string;
  refund: PartialCancellationRefund;
};
export type PartialCancellationBody = PartialCancellationSelection & {
  reason: CancelReason;
  expectedRefundAmount: Money;
};
export type PartialCancellationResult = {
  claimId: string;
  orderId: string;
  orderStatus: OrderStatus;
  status: OrderStatus;
  items: (PartialCancellationItem & { reason: OrderStatus })[];
  refund: PartialCancellationRefund;
  requestedAt: string;
};

export const MAX_PARTIAL_CANCELLATION_LINES = 50;

export function partialCancellationLimit(line: OrderDetailLine): number {
  const canceled = line.canceledQuantity;
  if (canceled == null || !Number.isInteger(canceled) || canceled < 0) return 0;
  return Math.max(0, Math.min(99, line.quantity - canceled));
}

export function canPartiallyCancel(order: OrderDetail): boolean {
  return (
    order.status.code === 'PAID' &&
    order.partialCancelable === true &&
    order.items.some((line) => partialCancellationLimit(line) > 0)
  );
}

export function partialCancellationSelection(
  order: OrderDetail,
  selected: Record<string, number>,
): PartialCancellationSelection | null {
  if (!canPartiallyCancel(order)) return null;
  const items: PartialCancellationItem[] = [];
  for (const line of order.items) {
    const quantity = selected[line.orderItemId] ?? 0;
    if (quantity === 0) continue;
    if (!Number.isInteger(quantity) || quantity < 1 || quantity > partialCancellationLimit(line)) {
      return null;
    }
    items.push({ orderItemId: line.orderItemId, quantity });
  }
  return items.length > 0 && items.length <= MAX_PARTIAL_CANCELLATION_LINES ? { items } : null;
}

export function partialCancellationFailure(
  cause: unknown,
  t: Dictionary['orders'],
  stage: 'quote' | 'submit',
) {
  const apiError = cause instanceof ApiError ? cause : null;
  // 본문과 헤더 오류가 함께 오면 상위 코드에 덮일 수 있다.
  const code = [apiError?.code, ...(apiError?.fieldErrors.map((error) => error.code) ?? [])].find(
    (code): code is string =>
      typeof code === 'string' && Object.hasOwn(t.partialCancellation.errors, code),
  );
  // 035 는 접수 전 거절이다. 앞 요청이 미확정이면 그 상태와 같은 본문을 유지한다.
  const keepConfirmation = code === 'ORDER_035';
  const retrySameAttempt =
    stage === 'submit' &&
    !keepConfirmation &&
    (!apiError ||
      code === 'ORDER_025' ||
      ['network', 'invalidResponse', 'unknownOutcome', 'unavailable'].includes(apiError.kind) ||
      (apiError.status ?? 0) >= 500);
  const codeMessage = code ? t.partialCancellation.errors[code] : undefined;
  const message =
    stage === 'quote' && code === 'ORDER_025'
      ? t.partialCancellation.quoteConflict
      : (codeMessage ??
        (retrySameAttempt ? t.partialCancellation.unknown : t.partialCancellation.failed));
  return {
    message,
    retrySameAttempt,
    keepConfirmation,
    refresh:
      code !== undefined &&
      ['ORDER_020', 'ORDER_025', 'ORDER_036', 'ORDER_048', 'ORDER_055'].includes(code),
    resetSelection: code === 'ORDER_048' || code === 'ORDER_049',
  };
}

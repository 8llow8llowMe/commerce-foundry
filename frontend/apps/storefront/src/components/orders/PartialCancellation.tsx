'use client';

import { ApiError, apiFetch, createIdempotencyKey } from '@cf/api-client';
import { Button } from '@cf/ui';
import { useId, useLayoutEffect, useRef, useState } from 'react';
import { useDictionary, useFormatMoney } from '@/components/i18n/LocaleProvider';
import { rateLimitTextOf } from '@/lib/auth/rate-limit';
import { fill } from '@/lib/i18n/format';
import { CANCEL_REASONS, type CancelReason, type OrderDetail } from '@/lib/orders/history';
import {
  canPartiallyCancel,
  MAX_PARTIAL_CANCELLATION_LINES,
  partialCancellationFailure,
  partialCancellationLimit,
  partialCancellationPath,
  partialCancellationQuotePath,
  partialCancellationSelection,
  type PartialCancellationBody,
  type PartialCancellationQuote,
  type PartialCancellationResult,
} from '@/lib/orders/partial-cancellation';

const REFUND_COMPONENTS = ['itemsAmount', 'shippingFeeRefund', 'shippingFeeRecharge'] as const;

type Attempt = {
  key: string;
  body: PartialCancellationBody;
  quote: PartialCancellationQuote;
};

export function PartialCancellation({
  order,
  coolingDown,
  refreshFailed,
  onWriteError,
  onRefresh,
  onAccepted,
  onSignedOut,
  onClose,
}: {
  order: OrderDetail;
  coolingDown: boolean;
  refreshFailed: boolean;
  onWriteError: (cause: unknown) => void;
  onRefresh: () => Promise<OrderDetail | null>;
  onAccepted: (result: PartialCancellationResult) => Promise<void>;
  onSignedOut: () => void;
  onClose: () => void;
}) {
  const { orders: t, auth } = useDictionary();
  const copy = t.partialCancellation;
  const formatMoney = useFormatMoney();
  const name = useId();
  const title = useRef<HTMLHeadingElement>(null);
  const busyNow = useRef(false);
  const [selected, setSelected] = useState<Record<string, number>>({});
  const [reason, setReason] = useState<CancelReason | null>(null);
  const [attempt, setAttempt] = useState<Attempt | null>(null);
  const [retrying, setRetrying] = useState(false);
  const [busy, setBusy] = useState<'quote' | 'submit' | 'refresh' | null>(null);
  const [error, setError] = useState<string | null>(null);

  const confirming = attempt !== null;
  useLayoutEffect(() => title.current?.focus(), [confirming]);

  const labels = order.items.map((line) =>
    [
      line.productName,
      line.optionName,
      ...line.customOptions.map(({ fieldKey, value }) => `${fieldKey}: ${value}`),
    ]
      .filter(Boolean)
      .join(' · '),
  );
  const lineLabels = new Map(
    order.items.map(({ orderItemId, productName }, index) => {
      const label = labels[index] ?? productName;
      return [
        orderItemId,
        labels.indexOf(label) === labels.lastIndexOf(label)
          ? label
          : fill(copy.numberedItem, { name: label, position: index + 1 }),
      ];
    }),
  );
  const selection = partialCancellationSelection(order, selected);
  const selectionLimitReached =
    Object.values(selected).filter((quantity) => quantity > 0).length >=
    MAX_PARTIAL_CANCELLATION_LINES;

  const refreshSelection = async () => {
    const latest = await onRefresh();
    if (!latest) return;
    // 새 상한에 맞춰 편집 중인 수량만 정리한다. 확인한 요청 본문은 그대로다.
    setSelected((current) =>
      Object.fromEntries(
        latest.items.flatMap((line) => {
          const quantity = current[line.orderItemId] ?? 0;
          return quantity > 0 && quantity <= partialCancellationLimit(line)
            ? [[line.orderItemId, quantity]]
            : [];
        }),
      ),
    );
  };

  const handleFailure = async (cause: unknown, stage: 'quote' | 'submit') => {
    onWriteError(cause);
    const rateLimitMessage = rateLimitTextOf(cause, auth);
    if (rateLimitMessage) {
      setError(rateLimitMessage);
      return;
    }
    if (cause instanceof ApiError && cause.kind === 'unauthorized') {
      if (retrying) setError(copy.signInToRetry);
      else onSignedOut();
      return;
    }
    const failure = partialCancellationFailure(cause, t, stage);
    setError(failure.message);
    if (failure.resetSelection) setSelected({});
    if (stage === 'submit' && !failure.keepConfirmation) {
      setRetrying(failure.retrySameAttempt);
      if (!failure.retrySameAttempt) setAttempt(null);
    }
    if (failure.refresh) await refreshSelection();
  };

  const quote = async () => {
    if (!selection || !reason || busyNow.current || coolingDown || refreshFailed) return;
    busyNow.current = true;
    setBusy('quote');
    setError(null);
    try {
      const quote = await apiFetch<PartialCancellationQuote>(
        partialCancellationQuotePath(order.orderId),
        {
          method: 'POST',
          json: selection,
        },
      );
      setAttempt({
        key: createIdempotencyKey(),
        body: {
          reason,
          items: selection.items,
          expectedRefundAmount: quote.refund.refundAmount,
        },
        quote,
      });
    } catch (cause) {
      await handleFailure(cause, 'quote');
    } finally {
      busyNow.current = false;
      setBusy(null);
    }
  };

  const submit = async () => {
    if (!attempt || busyNow.current || coolingDown) return;
    busyNow.current = true;
    setBusy('submit');
    setError(null);
    try {
      const result = await apiFetch<PartialCancellationResult>(
        partialCancellationPath(order.orderId),
        {
          method: 'POST',
          json: attempt.body,
          idempotencyKey: attempt.key,
        },
      );
      await onAccepted(result);
    } catch (cause) {
      await handleFailure(cause, 'submit');
    } finally {
      busyNow.current = false;
      setBusy(null);
    }
  };

  const recheck = async () => {
    if (busyNow.current) return;
    busyNow.current = true;
    setBusy('refresh');
    try {
      await refreshSelection();
    } finally {
      busyNow.current = false;
      setBusy(null);
    }
  };

  return (
    <section
      aria-labelledby={`${name}-title`}
      className="flex flex-col gap-4 border border-border p-5"
    >
      <h2 id={`${name}-title`} ref={title} tabIndex={-1} className="text-lg">
        {attempt ? copy.confirmTitle : copy.selectTitle}
      </h2>
      {attempt ? (
        <>
          <ul className="flex flex-col gap-1 text-sm">
            {attempt.body.items.map(({ orderItemId, quantity }) => {
              return (
                <li key={orderItemId} className="flex justify-between gap-4">
                  <span>{lineLabels.get(orderItemId)}</span>
                  <span>{fill(t.quantity, { count: quantity })}</span>
                </li>
              );
            })}
          </ul>
          <p className="text-sm">{t.cancelReasons[attempt.body.reason]}</p>
          <dl className="flex flex-col gap-2 border-t border-border pt-3 text-sm">
            {REFUND_COMPONENTS.map((key) => (
              <div key={key} className="flex justify-between gap-4">
                <dt>{copy[key]}</dt>
                <dd>{formatMoney(attempt.quote.refund[key])}</dd>
              </div>
            ))}
            <div className="flex justify-between gap-4 font-medium">
              <dt>{copy.refundAmount}</dt>
              <dd>{formatMoney(attempt.body.expectedRefundAmount)}</dd>
            </div>
          </dl>
        </>
      ) : canPartiallyCancel(order) ? (
        <>
          <fieldset className="flex flex-col gap-3" disabled={busy !== null}>
            <legend className="sr-only">{copy.selectTitle}</legend>
            {order.items.map((line) => {
              const max = partialCancellationLimit(line);
              if (max === 0) return null;
              const quantity = selected[line.orderItemId] ?? 0;
              const itemLabel = lineLabels.get(line.orderItemId) ?? line.productName;
              return (
                <label
                  key={line.orderItemId}
                  className="flex items-center justify-between gap-4 text-sm"
                >
                  <span>{itemLabel}</span>
                  <select
                    aria-label={fill(copy.quantity, { name: itemLabel })}
                    className="h-10 rounded-md border border-border bg-bg px-3 text-fg outline-none focus:ring-2 focus:ring-primary disabled:opacity-50"
                    disabled={selectionLimitReached && quantity === 0}
                    value={quantity}
                    onChange={(event) => {
                      const quantity = Number(event.currentTarget.value);
                      setSelected((previous) => ({ ...previous, [line.orderItemId]: quantity }));
                      setError(null);
                    }}
                  >
                    <option value={0}>{copy.none}</option>
                    {Array.from({ length: max }, (_, index) => index + 1).map((count) => (
                      <option key={count} value={count}>
                        {count}
                      </option>
                    ))}
                  </select>
                </label>
              );
            })}
            {selectionLimitReached && (
              <p className="text-sm text-muted-fg">{copy.selectionLimit}</p>
            )}
          </fieldset>
          <fieldset className="flex flex-col gap-2" disabled={busy !== null}>
            <legend className="mb-2 text-sm font-medium">{t.cancelReason}</legend>
            {CANCEL_REASONS.map((code) => (
              <label key={code} className="flex items-center gap-3 text-sm">
                <input
                  type="radio"
                  name={`${name}-reason`}
                  checked={reason === code}
                  onChange={() => {
                    setReason(code);
                    setError(null);
                  }}
                />
                {t.cancelReasons[code]}
              </label>
            ))}
          </fieldset>
        </>
      ) : (
        <p className="text-sm">{copy.unavailable}</p>
      )}
      {error && (
        <p
          role={retrying ? 'status' : 'alert'}
          className={retrying ? 'text-sm' : 'text-sm text-danger'}
        >
          {error}
        </p>
      )}
      {refreshFailed && (
        <p role="alert" className="text-sm text-danger">
          {copy.refreshFailed}
        </p>
      )}
      <div className="flex flex-wrap gap-2">
        {attempt ? (
          <Button
            className="h-12 flex-1"
            disabled={busy !== null || coolingDown}
            aria-busy={busy === 'submit'}
            onClick={() => void submit()}
          >
            {busy === 'submit' ? copy.submitting : retrying ? copy.retry : copy.submit}
          </Button>
        ) : (
          <Button
            className="h-12 flex-1"
            disabled={!selection || !reason || busy !== null || coolingDown || refreshFailed}
            aria-busy={busy === 'quote'}
            onClick={() => void quote()}
          >
            {busy === 'quote' ? copy.quoting : copy.quote}
          </Button>
        )}
        {attempt && !retrying && (
          <Button
            variant="secondary"
            className="h-12 flex-1"
            disabled={busy !== null}
            onClick={() => setAttempt(null)}
          >
            {copy.edit}
          </Button>
        )}
        {retrying || refreshFailed ? (
          <Button
            variant="secondary"
            className="h-12 flex-1"
            disabled={busy !== null}
            aria-busy={busy === 'refresh'}
            onClick={() => void recheck()}
          >
            {t.cancelRecheck}
          </Button>
        ) : (
          <Button
            variant="secondary"
            className="h-12 flex-1"
            disabled={busy !== null}
            onClick={onClose}
          >
            {t.cancelClose}
          </Button>
        )}
      </div>
    </section>
  );
}

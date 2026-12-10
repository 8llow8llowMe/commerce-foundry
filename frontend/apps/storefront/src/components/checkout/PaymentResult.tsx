'use client';

import { ApiError, apiFetch, createIdempotencyKey, type Money } from '@cf/api-client';
import { Button } from '@cf/ui';
import { useEffect, useRef, useState } from 'react';
import { SignedOutNotice } from '@/components/account/SignedOutNotice';
import { useDictionary, useFormatMoney } from '@/components/i18n/LocaleProvider';
import { Link } from '@/components/i18n/Link';
import {
  confirmFailure,
  confirmKeyFor,
  methodLabel,
  PAYMENT_CONFIRM_PATH,
  paymentOutcome,
  paymentPageHref,
  PAYMENTS_PATH,
  POLL_DELAYS_SEC,
  sessionKeyStorage,
  type ConfirmFailure,
  type PaymentConfirmRequest,
  type PaymentResponse,
  type SuccessReturn,
} from '@/lib/checkout/payment';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import { orderPageHref } from '@/lib/orders/history';
import { cooldownMsForSec } from '@/lib/retry-cooldown';

export type ResultView =
  | { kind: 'invalid' }
  | { kind: 'confirming' }
  | { kind: 'done'; payment: PaymentResponse }
  | { kind: 'failed'; payment: PaymentResponse }
  /** 승인 중 · 결과 미확정 — 상태 조회 중. exhausted 면 조회 간격을 다 돌았다 */
  | { kind: 'pending'; payment: PaymentResponse; exhausted: boolean }
  | { kind: 'error'; failure: Exclude<ConfirmFailure, { kind: 'signedOut' }> }
  | { kind: 'signedOut'; returnPath: string };

type Poll = { payment: PaymentResponse; step: number; manual: boolean };

/**
 * 결제 성공 복귀 화면(#27) — 토스가 `?paymentKey&orderId(=pgOrderId)&amount` 를 붙여 보낸다. 서버가 쿼리를 걸러 `result` 로 넘긴다(어긋나면 null).
 * 승인(`POST /api/v1/payments/confirm`)은 결제 시도마다 이 탭에 둔 같은 `Idempotency-Key` 로 보낸다 — 새로 고치거나 다시 확인해도
 * 서버가 처음 결과(현재 상태)를 돌려준다. StrictMode effect 이중 실행은 ref 로 막아 한 번만 보낸다. 자동으로 다시 보내지 않는다.
 * 결과 미확정(UNKNOWN · IN_PROGRESS)이면 상태 조회(GET)를 몇 번 하고, 그래도 모르면 다시 확인과 주문 상세를 제공한다.
 * 결제 완료 뒤 장바구니는 비우지 않는다(결제 완료 → 주문 반영은 BE #308 전이다).
 */
export function PaymentResult({
  result,
  returnPath,
}: {
  result: SuccessReturn | null;
  /** 로그인 뒤 돌아올 앱 경로(이 화면 · 같은 쿼리) */
  returnPath: string;
}) {
  const t = useDictionary().payment;
  const formatMoney = useFormatMoney();
  const [view, setView] = useState<ResultView>(
    result ? { kind: 'confirming' } : { kind: 'invalid' },
  );
  const [confirmRun, setConfirmRun] = useState(0);
  const [poll, setPoll] = useState<Poll | null>(null);
  const [blocked, setBlocked] = useState<number | null>(null);
  // 보낸 승인 시도(confirmRun) — 같은 시도를 두 번 보내지 않는다
  const sent = useRef<number | null>(null);
  const content = useRef<HTMLDivElement>(null);
  const focusOutcome = useRef(false);
  const pollingAgain = poll?.manual === true && poll.step < POLL_DELAYS_SEC.length;
  const body = result ? JSON.stringify(result.confirm) : null;

  // 결과를 화면으로. 미확정이면 다음 조회를 잡는다
  const showRef = useRef((payment: PaymentResponse, nextStep: number, manual = false) => {
    const outcome = paymentOutcome(payment);
    if (manual && outcome !== 'pending') {
      focusOutcome.current = content.current?.contains(document.activeElement) ?? false;
    }
    if (outcome === 'done') {
      setPoll(null);
      setView({ kind: 'done', payment });
    } else if (outcome === 'failed') {
      setPoll(null);
      setView({ kind: 'failed', payment });
    } else if (outcome === 'pending') {
      setPoll({ payment, step: nextStep, manual });
      setView({ kind: 'pending', payment, exhausted: nextStep >= POLL_DELAYS_SEC.length });
    } else {
      setPoll(null);
      setView({
        kind: 'error',
        failure: { kind: 'final', message: t.invalidReturn, cartLink: false },
      });
    }
  });

  // 승인 — 같은 탭 · 같은 결제 시도는 같은 키
  useEffect(() => {
    if (!body || sent.current === confirmRun) return;
    sent.current = confirmRun;
    const confirm = JSON.parse(body) as PaymentConfirmRequest;
    const idempotencyKey = confirmKeyFor(
      confirm.pgOrderId,
      sessionKeyStorage(),
      createIdempotencyKey,
    );
    apiFetch<PaymentResponse>(PAYMENT_CONFIRM_PATH, {
      method: 'POST',
      json: confirm,
      idempotencyKey,
    }).then(
      (payment) => showRef.current(payment, 0),
      (cause: unknown) => {
        const failure = confirmFailure(cause, t);
        if (failure.kind === 'signedOut') {
          setView({ ...failure, returnPath });
          return;
        }
        if (
          failure.kind === 'recheck' &&
          (failure.retryAfterSec !== null || isRateLimited(cause))
        ) {
          setBlocked(Date.now() + cooldownMsForSec(failure.retryAfterSec));
        }
        setView({ kind: 'error', failure });
      },
    );
  }, [body, confirmRun, returnPath, t]);

  // 미확정 결제 상태 조회(GET — 부수 효과 없음). 간격을 다 돌면 멈춘다
  useEffect(() => {
    if (!poll) return;
    const delay = POLL_DELAYS_SEC[poll.step];
    if (delay === undefined) return;
    const request = new AbortController();
    const timer = setTimeout(() => {
      apiFetch<PaymentResponse>(`${PAYMENTS_PATH}/${encodeURIComponent(poll.payment.paymentId)}`, {
        signal: request.signal,
      }).then(
        (payment) => {
          if (!request.signal.aborted) showRef.current(payment, poll.step + 1, poll.manual);
        },
        (cause: unknown) => {
          if (request.signal.aborted) return;
          if (cause instanceof ApiError && cause.kind === 'unauthorized') {
            if (poll.manual) {
              focusOutcome.current = content.current?.contains(document.activeElement) ?? false;
            }
            setPoll(null);
            // 승인을 이미 보냈으므로 로그인 뒤 결제 콜백으로 되돌아가지 않는다.
            setView({ kind: 'signedOut', returnPath: orderPageHref(poll.payment.orderId) });
            return;
          }
          // 일시 장애는 다음 간격에 다시 본다
          const next = poll.step + 1;
          setPoll({ ...poll, step: next });
          setView((current) =>
            current.kind === 'pending'
              ? { ...current, exhausted: next >= POLL_DELAYS_SEC.length }
              : current,
          );
        },
      );
    }, delay * 1000);
    return () => {
      clearTimeout(timer);
      request.abort();
    };
  }, [poll]);

  // 다시 확인 버튼 쿨다운(429 · `PAYMENT_010`)
  useEffect(() => {
    if (blocked === null) return;
    const timer = setTimeout(() => setBlocked(null), Math.max(0, blocked - Date.now()));
    return () => clearTimeout(timer);
  }, [blocked]);

  // 수동 조회로 기존 조작 요소가 사라질 때, 화면 안에 있던 초점만 새 결과로 옮긴다
  useEffect(() => {
    if (!focusOutcome.current) return;
    focusOutcome.current = false;
    const active = document.activeElement;
    if (active !== document.body && !content.current?.contains(active)) return;
    const outcome = content.current?.querySelector<HTMLElement>('[role="status"], [role="alert"]');
    if (outcome) {
      outcome.tabIndex = -1;
      outcome.focus();
    }
  }, [view.kind]);

  return (
    <div ref={content}>
      {view.kind === 'signedOut' ? (
        <SignedOutNotice returnPath={view.returnPath} />
      ) : (
        <PaymentResultView
          view={view}
          t={t}
          formatMoney={formatMoney}
          repayOrderId={result?.orderId ?? null}
          recheckBlocked={blocked !== null}
          pollingAgain={pollingAgain}
          onRecheck={() => {
            setView({ kind: 'confirming' });
            setConfirmRun((n) => n + 1);
          }}
          onPollAgain={() => {
            // 재확인 중 키나 클릭이 다시 들어와도 새 타이머를 만들지 않는다
            if (pollingAgain) return;
            setPoll((current) =>
              current && current.step >= POLL_DELAYS_SEC.length
                ? { ...current, step: 0, manual: true }
                : current,
            );
          }}
        />
      )}
    </div>
  );
}

const isRateLimited = (cause: unknown) => cause instanceof ApiError && cause.kind === 'rateLimited';

/** 결과 화면 — 상태(view)만 보고 그린다 */
export function PaymentResultView({
  view,
  t,
  formatMoney,
  repayOrderId,
  recheckBlocked,
  pollingAgain = false,
  onRecheck,
  onPollAgain,
}: {
  view: Exclude<ResultView, { kind: 'signedOut' }>;
  t: Dictionary['payment'];
  formatMoney: (money: Money) => string;
  /** 다시 결제할 주문(복귀 쿼리의 order). 없으면 장바구니로 */
  repayOrderId: string | null;
  recheckBlocked: boolean;
  pollingAgain?: boolean;
  onRecheck: () => void;
  onPollAgain: () => void;
}) {
  const dict = useDictionary();
  const box = 'flex flex-col items-center gap-4 py-16 text-center';
  const link = 'text-sm underline underline-offset-4';
  const cartLink = (
    <Link href="/cart" className={link}>
      {dict.checkout.backToCart}
    </Link>
  );

  switch (view.kind) {
    case 'invalid':
      return (
        <div className={box}>
          <p role="alert" className="text-sm text-danger">
            {t.invalidReturn}
          </p>
          {cartLink}
        </div>
      );
    case 'confirming':
      return (
        <p role="status" className="py-16 text-center text-sm text-muted-fg">
          {t.confirming}
        </p>
      );
    case 'done':
      return (
        <section aria-labelledby="payment-done" className="flex max-w-xl flex-col gap-8">
          <h2 id="payment-done" role="status" className="text-xl">
            {t.done}
          </h2>
          <PaymentDetails payment={view.payment} t={t} formatMoney={formatMoney} />
          <Link href={orderPageHref(view.payment.orderId)} className={link}>
            {dict.orders.detailTitle}
          </Link>
        </section>
      );
    case 'failed':
      return (
        <div className={box}>
          <p role="alert" className="text-sm text-danger">
            {t.failed}
          </p>
          <Link href={paymentPageHref(view.payment.orderId)} className={link}>
            {t.payAgain}
          </Link>
        </div>
      );
    case 'pending': {
      const showRecovery = view.exhausted || pollingAgain;
      return (
        <div className={box}>
          <p role={showRecovery ? 'alert' : 'status'} className="text-sm text-muted-fg">
            {showRecovery ? t.pendingLong : t.pending}
          </p>
          {showRecovery && (
            <>
              <Button
                variant="secondary"
                aria-disabled={pollingAgain}
                className="aria-disabled:cursor-default aria-disabled:opacity-50"
                onClick={onPollAgain}
              >
                {t.checkAgain}
              </Button>
              <Link href={orderPageHref(view.payment.orderId)} className={link}>
                {dict.orders.detailTitle}
              </Link>
              <p role="status" className={pollingAgain ? 'text-sm text-muted-fg' : 'sr-only'}>
                {pollingAgain ? t.pending : ''}
              </p>
            </>
          )}
        </div>
      );
    }
    case 'error': {
      const { failure } = view;
      return (
        <div className={box}>
          <p role="alert" className="text-sm text-danger">
            {failure.message}
          </p>
          {failure.kind === 'recheck' && (
            <Button variant="secondary" disabled={recheckBlocked} onClick={onRecheck}>
              {t.checkAgain}
            </Button>
          )}
          {failure.kind === 'repay' &&
            (repayOrderId ? (
              <Link href={paymentPageHref(repayOrderId)} className={link}>
                {t.payAgain}
              </Link>
            ) : (
              cartLink
            ))}
          {failure.kind === 'final' && failure.cartLink && cartLink}
        </div>
      );
    }
  }
}

/** 결제 완료 내용 — 서버 값 그대로 */
function PaymentDetails({
  payment,
  t,
  formatMoney,
}: {
  payment: PaymentResponse;
  t: Dictionary['payment'];
  formatMoney: (money: Money) => string;
}) {
  const method = methodLabel(payment);
  return (
    <dl className="flex flex-col gap-2 bg-muted px-5 py-4 text-sm">
      <div className="flex justify-between gap-4">
        <dt className="text-muted-fg">{t.orderNumber}</dt>
        <dd>{payment.orderId}</dd>
      </div>
      <div className="flex justify-between gap-4">
        <dt className="text-muted-fg">{t.orderName}</dt>
        <dd className="min-w-0 text-right">{payment.orderName}</dd>
      </div>
      {method && (
        <div className="flex justify-between gap-4">
          <dt className="text-muted-fg">{t.methods}</dt>
          <dd>{method}</dd>
        </div>
      )}
      <div className="flex justify-between gap-4 text-base">
        <dt>{t.amount}</dt>
        <dd className="font-medium">{formatMoney(payment.amount)}</dd>
      </div>
    </dl>
  );
}

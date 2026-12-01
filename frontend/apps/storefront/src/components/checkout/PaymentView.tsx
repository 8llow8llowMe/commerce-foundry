'use client';

import { apiFetch } from '@cf/api-client';
import { Button } from '@cf/ui';
import {
  ANONYMOUS,
  loadTossPayments,
  type TossPaymentsWidgets,
} from '@tosspayments/tosspayments-sdk';
import { useEffect, useId, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { SignedOutNotice } from '@/components/account/SignedOutNotice';
import {
  useDictionary,
  useFormatMoney,
  useLocale,
  useLocalePrefix,
} from '@/components/i18n/LocaleProvider';
import { Link } from '@/components/i18n/Link';
import { formatDueAt } from '@/lib/checkout/order';
import {
  paymentOutcome,
  paymentPageHref,
  paymentReturnUrls,
  PAYMENTS_PATH,
  prepareFailure,
  requestFailure,
  type PaymentPrepared,
  type PrepareFailure,
} from '@/lib/checkout/payment';
import { fill } from '@/lib/i18n/format';
import { useRetryCooldown } from '@/lib/use-retry-cooldown';

type Prepared =
  | { kind: 'loading' }
  | { kind: 'ready'; payment: PaymentPrepared }
  | { kind: 'failed'; failure: Exclude<PrepareFailure, { kind: 'signedOut' }> }
  | { kind: 'signedOut' };

type Widget =
  { kind: 'loading' } | { kind: 'ready'; widgets: TossPaymentsWidgets } | { kind: 'failed' };

/**
 * 결제 화면(#27). 결제 준비(`POST /api/v1/payments {orderId}`)로 결제 시도를 받고, READY 면 토스 결제위젯을 띄운다.
 * 결제 준비는 주문당 활성 시도 하나라 멱등 키가 없다 — 다시 불러도 같은 시도(200)거나 새 시도(201)다.
 * 위젯에는 준비 응답의 금액 · 주문명 · pgOrderId 를 그대로 넘긴다(클라이언트에서 금액을 계산하지 않는다). 고객 식별자는 넘기지 않는다(ANONYMOUS).
 * 승인 중 · 확인 중 · 완료 시도면 위젯을 띄우지 않는다 — 같은 주문을 다시 결제하면 이중 결제 위험이 있다.
 * `clientKey` 가 없으면(빌드에 결제위젯 키가 없다) 결제를 받을 수 없다고 안내한다.
 */
export function PaymentView(props: { orderId: string; clientKey: string | null }) {
  return <PaymentForOrder key={props.orderId} {...props} />;
}

function PaymentForOrder({ orderId, clientKey }: { orderId: string; clientKey: string | null }) {
  const t = useDictionary().payment;
  const checkoutText = useDictionary().checkout;
  const locale = useLocale();
  const formatMoney = useFormatMoney();
  const cooldown = useRetryCooldown();
  const { startFrom } = cooldown;
  const [prepared, setPrepared] = useState<Prepared>({ kind: 'loading' });
  const [prepareKey, setPrepareKey] = useState(0);
  // 결제 준비. 상태는 응답 콜백에서만 바꾼다
  useEffect(() => {
    let alive = true;
    apiFetch<PaymentPrepared>(PAYMENTS_PATH, { method: 'POST', json: { orderId } }).then(
      (payment) => alive && setPrepared({ kind: 'ready', payment }),
      (cause: unknown) => {
        if (!alive) return;
        startFrom(cause);
        const failure = prepareFailure(cause, t);
        setPrepared(failure.kind === 'signedOut' ? failure : { kind: 'failed', failure });
      },
    );
    return () => {
      alive = false;
    };
  }, [orderId, prepareKey, startFrom, t]);

  if (prepared.kind === 'signedOut') {
    return <SignedOutNotice returnPath={paymentPageHref(orderId)} />;
  }
  if (prepared.kind === 'loading') {
    return (
      <p role="status" className="py-16 text-center text-sm text-muted-fg">
        {t.loading}
      </p>
    );
  }
  if (prepared.kind === 'failed') {
    const { failure } = prepared;
    return (
      <div className="flex flex-col items-center gap-4 py-16 text-center">
        <p role="alert" className="text-sm text-danger">
          {failure.message}
        </p>
        {failure.kind === 'retry' ? (
          <Button
            variant="secondary"
            disabled={cooldown.coolingDown}
            onClick={() => {
              setPrepared({ kind: 'loading' });
              setPrepareKey((n) => n + 1);
            }}
          >
            {t.retry}
          </Button>
        ) : (
          <Link href="/cart" className="text-sm underline underline-offset-4">
            {checkoutText.backToCart}
          </Link>
        )}
      </div>
    );
  }

  const payment = prepared.payment;
  const ready = paymentOutcome(payment) === 'ready';

  return (
    <PaymentSummary
      payment={prepared.payment}
      formatMoney={formatMoney}
      dueAt={formatDueAt(prepared.payment.paymentDueAt, locale)}
      t={t}
    >
      {!ready ? (
        <NotPayable outcome={paymentOutcome(prepared.payment)} t={t} />
      ) : !clientKey ? (
        <p role="alert" className="text-sm text-danger">
          {t.unavailable}
        </p>
      ) : (
        <TossWidget
          key={JSON.stringify([
            payment.pgOrderId,
            payment.amount.currency,
            payment.amount.amount,
            clientKey,
          ])}
          payment={payment}
          clientKey={clientKey}
        />
      )}
    </PaymentSummary>
  );
}

function TossWidget({ payment, clientKey }: { payment: PaymentPrepared; clientKey: string }) {
  const t = useDictionary().payment;
  const locale = useLocale();
  const prefix = useLocalePrefix();
  const scopeId = useId();
  const [widget, setWidget] = useState<Widget>({ kind: 'loading' });
  const [widgetKey, setWidgetKey] = useState(0);
  const [paying, setPaying] = useState(false);
  const [notice, setNotice] = useState<{ canceled: boolean; message: string } | null>(null);
  const payingNow = useRef(false);
  const methodsId = scopeId + '-payment-methods-' + widgetKey;
  const agreementId = scopeId + '-payment-agreement-' + widgetKey;
  const { currency, amount: value } = payment.amount;

  useLayoutEffect(() => {
    let current = true;
    type WidgetHandle = { destroy: () => Promise<void> };
    const handles = new Set<WidgetHandle>();
    const destroyed = new WeakSet<WidgetHandle>();

    async function destroy(handle: WidgetHandle) {
      if (destroyed.has(handle)) return;
      destroyed.add(handle);
      try {
        await handle.destroy();
      } catch {
        // SDK 정리 오류는 남기지 않는다.
      }
    }

    function dispose() {
      current = false;
      for (const handle of handles) void destroy(handle);
      handles.clear();
    }

    async function renderPart(render: () => Promise<WidgetHandle>) {
      if (!current) return;
      const handle = await render();
      if (current) handles.add(handle);
      else void destroy(handle);
    }

    async function initialize() {
      if (!current) return;
      try {
        const toss = await loadTossPayments(clientKey);
        if (!current) return;
        const widgets = toss.widgets({ customerKey: ANONYMOUS });
        await widgets.setAmount({ currency, value });
        if (!current) return;
        await Promise.all([
          renderPart(() => widgets.renderPaymentMethods({ selector: '[id="' + methodsId + '"]' })),
          renderPart(() => widgets.renderAgreement({ selector: '[id="' + agreementId + '"]' })),
        ]);
        if (current) setWidget({ kind: 'ready', widgets });
      } catch {
        // 오류 내용(키 포함 가능)은 남기지 않는다.
        if (current) {
          dispose();
          setWidget({ kind: 'failed' });
        }
      }
    }
    // StrictMode의 첫 설정과 정리가 끝난 뒤 현재 시도만 SDK를 시작한다.
    queueMicrotask(() => void initialize());
    return dispose;
  }, [clientKey, currency, value, methodsId, agreementId]);

  const pay = async () => {
    if (payingNow.current || widget.kind !== 'ready') return;
    payingNow.current = true;
    setPaying(true);
    setNotice(null);
    try {
      await widget.widgets.requestPayment({
        orderId: payment.pgOrderId,
        orderName: payment.orderName,
        ...paymentReturnUrls(window.location.origin, prefix, payment.orderId),
      });
    } catch (cause) {
      setNotice(requestFailure(cause, t, locale));
    } finally {
      payingNow.current = false;
      setPaying(false);
    }
  };

  return (
    <div className="flex flex-col gap-4">
      <h2 className="text-lg">{t.methods}</h2>
      {widget.kind === 'loading' && (
        <p role="status" className="text-sm text-muted-fg">
          {t.widgetLoading}
        </p>
      )}
      {widget.kind === 'failed' ? (
        <div role="alert" className="flex flex-col items-start gap-3 text-sm">
          <p className="text-danger">{t.widgetFailed}</p>
          <Button
            variant="secondary"
            onClick={() => {
              setWidget({ kind: 'loading' });
              setWidgetKey((n) => n + 1);
            }}
          >
            {t.retry}
          </Button>
        </div>
      ) : (
        // 이전 시도의 SDK가 늦게 끝나도 새 위젯 자리를 가리킬 수 없다.
        <div key={widgetKey} className="flex flex-col gap-2">
          <div id={methodsId} />
          <div id={agreementId} />
        </div>
      )}
      <Button
        className="h-12 w-full"
        disabled={widget.kind !== 'ready' || paying}
        aria-busy={paying}
        onClick={() => void pay()}
      >
        {paying ? t.paying : t.pay}
      </Button>
      {notice && (
        <p
          role={notice.canceled ? 'status' : 'alert'}
          className={notice.canceled ? 'text-sm text-muted-fg' : 'text-sm text-danger'}
        >
          {notice.message}
        </p>
      )}
    </div>
  );
}

/** 결제할 주문 요약 — 주문 번호 · 주문명 · 서버 금액 · 결제 기한 */
export function PaymentSummary({
  payment,
  formatMoney,
  dueAt,
  t,
  children,
}: {
  payment: PaymentPrepared;
  formatMoney: (money: PaymentPrepared['amount']) => string;
  dueAt: string;
  t: ReturnType<typeof useDictionary>['payment'];
  children: ReactNode;
}) {
  return (
    <div className="flex max-w-xl flex-col gap-8">
      <dl className="flex flex-col gap-2 bg-muted px-5 py-4 text-sm">
        <div className="flex justify-between gap-4">
          <dt className="text-muted-fg">{t.orderNumber}</dt>
          <dd>{payment.orderId}</dd>
        </div>
        <div className="flex justify-between gap-4">
          <dt className="text-muted-fg">{t.orderName}</dt>
          <dd className="min-w-0 text-right">{payment.orderName}</dd>
        </div>
        <div className="flex justify-between gap-4 text-base">
          <dt>{t.amount}</dt>
          <dd className="font-medium">{formatMoney(payment.amount)}</dd>
        </div>
      </dl>
      <p className="text-sm text-muted-fg">{fill(t.paymentDue, { time: dueAt })}</p>
      {children}
    </div>
  );
}

/** 준비 응답이 READY 가 아니다 — 위젯을 띄우지 않는다 */
export function NotPayable({
  outcome,
  t,
}: {
  outcome: ReturnType<typeof paymentOutcome>;
  t: ReturnType<typeof useDictionary>['payment'];
}) {
  if (outcome === 'done') {
    return (
      <p role="status" className="text-sm">
        {t.alreadyPaid}
      </p>
    );
  }
  // 승인 중 · 확인 중 · 그 밖(취소 계열 등) — 다시 결제를 두지 않는다
  return (
    <p role="alert" className="text-sm text-danger">
      {outcome === 'pending' ? t.inProgress : t.invalidOrder}
    </p>
  );
}

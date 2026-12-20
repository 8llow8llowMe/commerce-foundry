// @vitest-environment jsdom
import { StrictMode, act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type {} from 'vitest/jsdom';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import type { PaymentPrepared, PaymentResponse, SuccessReturn } from '@/lib/checkout/payment';
import {
  PAYMENT_CONFIRM_PATH,
  PAYMENT_RETRY_AFTER_SEC,
  PAYMENTS_PATH,
  POLL_DELAYS_SEC,
  readFailReturn,
} from '@/lib/checkout/payment';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import { PaymentFailed } from './PaymentFailed';
import { PaymentResult } from './PaymentResult';
import { PaymentView } from './PaymentView';

const sdk = vi.hoisted(() => ({ load: vi.fn(), anonymous: 'synthetic-anonymous' }));
vi.mock('@tosspayments/tosspayments-sdk', () => ({
  ANONYMOUS: sdk.anonymous,
  loadTossPayments: sdk.load,
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn(), refresh: vi.fn() }) }));

const t = ko.payment;
const syntheticKey = 'synthetic-widget-fixture';
const prepared: PaymentPrepared = {
  paymentId: '501',
  orderId: '42',
  pgOrderId: '501501',
  status: { code: 'READY', name: '준비', description: '' },
  amount: { amount: 39000, currency: 'KRW' },
  orderName: '합성 주문',
  method: null,
  easyPayProvider: null,
  approvedAt: null,
  failure: null,
  paymentDueAt: '2026-11-02T01:30:00Z',
};
const result: SuccessReturn = {
  confirm: { paymentKey: 'synthetic-pk', pgOrderId: prepared.pgOrderId, amount: prepared.amount },
  orderId: prepared.orderId,
};
const returnPath = '/checkout/payment/success?order=42';

function paymentResponse(status: 'UNKNOWN' | 'DONE'): PaymentResponse {
  return {
    ...prepared,
    status: { code: status, name: status, description: '' },
    method: null,
    easyPayProvider: null,
    approvedAt: status === 'DONE' ? '2026-11-02T01:00:00Z' : null,
    failure: null,
  };
}

function reply(body: unknown, status = 200, resultCode: string | null = null) {
  return Response.json(
    {
      dataHeader: { success: status < 400, resultCode, resultMessage: null, fieldErrors: null },
      dataBody: body,
    },
    { status },
  );
}

function widgetFixture() {
  const methods = { destroy: vi.fn().mockResolvedValue(undefined) };
  const agreement = { destroy: vi.fn().mockResolvedValue(undefined) };
  const widgets = {
    setAmount: vi.fn().mockResolvedValue(undefined),
    renderPaymentMethods: vi.fn().mockResolvedValue(methods),
    renderAgreement: vi.fn().mockResolvedValue(agreement),
    requestPayment: vi.fn().mockResolvedValue(undefined),
  };
  return { methods, agreement, widgets, sdkInstance: { widgets: vi.fn(() => widgets) } };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason: unknown) => void;
  const promise = new Promise<T>((done, fail) => {
    resolve = done;
    reject = fail;
  });
  return { promise, resolve, reject };
}

let container: HTMLDivElement;
let root: Root;
let fetchMock: ReturnType<typeof vi.fn<typeof fetch>>;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  fetchMock = vi.fn<typeof fetch>();
  vi.stubGlobal('fetch', fetchMock);
  sdk.load.mockReset();
  window.sessionStorage.clear();
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
});

afterEach(async () => {
  await act(async () => root.unmount());
  container.remove();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

async function render(element: ReactNode) {
  await act(async () => root.render(element));
  await act(async () => {});
}

function button(label: string) {
  const found = [...container.querySelectorAll('button')].find(
    (item) => item.textContent === label,
  );
  if (!found) throw new Error('Expected synthetic fixture button was not rendered');
  return found;
}

function requestMethod(init?: RequestInit) {
  return init?.method ?? 'GET';
}

describe.each([
  { locale: 'ko', prefix: '', dict: ko, displayedAmount: '73,123원' },
  { locale: 'en', prefix: '/en', dict: en, displayedAmount: '₩73,123' },
] as const)('domestic payment currency ($locale)', ({ locale, prefix, dict, displayedAmount }) => {
  it.each(['default', 'USD'] as const)(
    'uses the prepared KRW amount with catalog preference %s',
    async (preference) => {
      const { cookieJar } = jsdom;
      const url = window.location.href;
      const { widgets, sdkInstance } = widgetFixture();
      const serverPayment: PaymentPrepared = {
        ...prepared,
        amount: { amount: 73123, currency: 'KRW' },
      };

      try {
        // Catalog preference is stored as HttpOnly and never passed to PaymentView.
        if (preference === 'USD') {
          cookieJar.setCookieSync('cf_catalog_currency=USD; Path=/; HttpOnly; SameSite=Lax', url);
        }
        expect(cookieJar.getCookieStringSync(url)).toBe(
          preference === 'USD' ? 'cf_catalog_currency=USD' : '',
        );
        expect(document.cookie).not.toContain('cf_catalog_currency');
        fetchMock.mockResolvedValueOnce(reply(serverPayment));
        sdk.load.mockResolvedValue(sdkInstance);

        await render(
          <LocaleProvider locale={locale} prefix={prefix} dict={dict}>
            <PaymentView orderId={serverPayment.orderId} clientKey={syntheticKey} />
          </LocaleProvider>,
        );

        const amount = [...container.querySelectorAll('dt')].find(
          (term) => term.textContent === dict.payment.amount,
        );
        expect(amount?.nextElementSibling?.textContent).toBe(displayedAmount);
        expect(button(dict.payment.pay).disabled).toBe(false);
        expect(widgets.setAmount.mock.calls).toEqual([[{ currency: 'KRW', value: 73123 }]]);
        expect(widgets.requestPayment).not.toHaveBeenCalled();
        expect(fetchMock).toHaveBeenCalledTimes(1);
        const [path, request] = fetchMock.mock.calls[0]!;
        expect(path).toBe(PAYMENTS_PATH);
        expect(requestMethod(request)).toBe('POST');
        expect(JSON.parse(String(request?.body))).toEqual({ orderId: serverPayment.orderId });
      } finally {
        cookieJar.setCookieSync('cf_catalog_currency=; Path=/; HttpOnly; Max-Age=0', url);
      }
    },
  );
});

describe('domestic payment synthetic component audit', () => {
  it('passes server preparation to the widget, locks duplicate clicks, and lets the same order retry after SDK cancel', async () => {
    const { widgets, sdkInstance } = widgetFixture();
    const first = deferred<void>();
    fetchMock.mockResolvedValueOnce(reply(prepared));
    sdk.load.mockResolvedValue(sdkInstance);
    widgets.requestPayment.mockImplementationOnce(() => first.promise);

    await render(<PaymentView orderId="42" clientKey={syntheticKey} />);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [path, prepare] = fetchMock.mock.calls[0]!;
    expect(path).toBe(PAYMENTS_PATH);
    expect(requestMethod(prepare)).toBe('POST');
    expect(JSON.parse(String(prepare?.body))).toEqual({ orderId: '42' });
    expect(sdk.load).toHaveBeenCalledWith(syntheticKey);
    expect(sdkInstance.widgets).toHaveBeenCalledWith({ customerKey: sdk.anonymous });
    expect(widgets.setAmount).toHaveBeenCalledWith({ currency: 'KRW', value: 39000 });
    const methods = widgets.renderPaymentMethods.mock.calls[0]![0].selector;
    const agreement = widgets.renderAgreement.mock.calls[0]![0].selector;
    expect(container.querySelector(methods)?.id).toMatch(/-payment-methods-0$/);
    expect(container.querySelector(agreement)?.id).toMatch(/-payment-agreement-0$/);

    const pay = button(t.pay);
    await act(async () => {
      pay.click();
      pay.click();
    });
    expect(widgets.requestPayment).toHaveBeenCalledTimes(1);
    expect(widgets.requestPayment).toHaveBeenCalledWith({
      orderId: prepared.pgOrderId,
      orderName: prepared.orderName,
      successUrl: window.location.origin + '/checkout/payment/success?order=42',
      failUrl: window.location.origin + '/checkout/payment/fail?order=42',
    });
    await act(async () => first.reject({ code: 'USER_CANCEL' }));
    expect(container.querySelector('[role="status"]')?.textContent).toBe(t.canceled);
    await act(async () => button(t.pay).click());
    expect(widgets.requestPayment).toHaveBeenCalledTimes(2);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('waits for a new order’s own widget when the previous setup completes late', async () => {
    const older = widgetFixture();
    const newer = widgetFixture();
    const olderLoad = deferred<typeof older.sdkInstance>();
    const newerLoad = deferred<typeof newer.sdkInstance>();
    const secondOrder = {
      ...prepared,
      orderId: '43',
      paymentId: '502',
      pgOrderId: '502502',
      amount: { amount: 59000, currency: 'KRW' },
    } satisfies PaymentPrepared;
    sdk.load.mockReturnValueOnce(olderLoad.promise).mockReturnValueOnce(newerLoad.promise);
    fetchMock.mockResolvedValueOnce(reply(prepared)).mockResolvedValueOnce(reply(secondOrder));

    await render(<PaymentView orderId="42" clientKey={syntheticKey} />);
    expect(button(t.pay).disabled).toBe(true);
    await render(<PaymentView orderId="43" clientKey={syntheticKey} />);
    expect(sdk.load).toHaveBeenCalledTimes(2);

    await act(async () => olderLoad.resolve(older.sdkInstance));
    const payWhileNewerLoads = button(t.pay);
    // Only the synthetic SDK can see this request. A stale widget must never receive the new order.
    if (!payWhileNewerLoads.disabled) {
      await act(async () => payWhileNewerLoads.click());
    }
    expect(older.widgets.setAmount).not.toHaveBeenCalled();
    expect(older.widgets.renderPaymentMethods).not.toHaveBeenCalled();
    expect(older.widgets.requestPayment).not.toHaveBeenCalled();
    expect(payWhileNewerLoads.disabled).toBe(true);

    await act(async () => newerLoad.resolve(newer.sdkInstance));
    expect(newer.widgets.setAmount).toHaveBeenCalledWith({ currency: 'KRW', value: 59000 });
    await act(async () => button(t.pay).click());
    expect(newer.widgets.requestPayment).toHaveBeenCalledWith(
      expect.objectContaining({ orderId: secondOrder.pgOrderId }),
    );
  });

  it('does not render a widget unmounted during amount setup into a restarted page', async () => {
    const older = widgetFixture();
    const newer = widgetFixture();
    const amount = deferred<void>();
    older.widgets.setAmount.mockReturnValueOnce(amount.promise);
    sdk.load.mockResolvedValueOnce(older.sdkInstance).mockResolvedValueOnce(newer.sdkInstance);
    fetchMock.mockImplementation(async () => reply(prepared));

    const payment = (
      <StrictMode>
        <PaymentView orderId="42" clientKey={syntheticKey} />
      </StrictMode>
    );
    await render(payment);
    expect(sdk.load).toHaveBeenCalledTimes(1);
    expect(older.widgets.setAmount).toHaveBeenCalledTimes(1);
    expect(older.widgets.renderPaymentMethods).not.toHaveBeenCalled();
    const olderMethods = container.querySelector('[id$="-payment-methods-0"]');
    expect(olderMethods).not.toBeNull();

    await render(null);
    await render(payment);
    expect(sdk.load).toHaveBeenCalledTimes(2);
    const newerSelector = newer.widgets.renderPaymentMethods.mock.calls[0]![0].selector;
    expect(container.querySelector(newerSelector)).not.toBeNull();
    expect(container.querySelector(newerSelector)?.id).not.toBe(olderMethods?.id);
    await act(async () => amount.resolve(undefined));

    expect(olderMethods?.isConnected).toBe(false);
    expect(older.widgets.renderPaymentMethods).not.toHaveBeenCalled();
    expect(older.widgets.renderAgreement).not.toHaveBeenCalled();
    await act(async () => button(t.pay).click());
    expect(newer.widgets.requestPayment).toHaveBeenCalledTimes(1);
    expect(older.widgets.requestPayment).not.toHaveBeenCalled();
  });

  it('destroys the successful part once when setup partially fails and retries cleanly', async () => {
    const failedAttempt = widgetFixture();
    const retry = widgetFixture();
    failedAttempt.widgets.renderAgreement.mockRejectedValueOnce(
      new Error('synthetic render rejection'),
    );
    failedAttempt.methods.destroy.mockRejectedValueOnce(new Error('synthetic cleanup rejection'));
    sdk.load
      .mockResolvedValueOnce(failedAttempt.sdkInstance)
      .mockResolvedValueOnce(retry.sdkInstance);
    fetchMock.mockResolvedValueOnce(reply(prepared));

    await render(<PaymentView orderId="42" clientKey={syntheticKey} />);
    expect(container.textContent).toContain(t.widgetFailed);
    expect(failedAttempt.methods.destroy).toHaveBeenCalledTimes(1);
    expect(failedAttempt.agreement.destroy).not.toHaveBeenCalled();
    const failedSelector = failedAttempt.widgets.renderPaymentMethods.mock.calls[0]![0].selector;

    await act(async () => button(t.retry).click());
    const retrySelector = retry.widgets.renderPaymentMethods.mock.calls[0]![0].selector;
    expect(retrySelector).not.toBe(failedSelector);
    expect(button(t.pay).disabled).toBe(false);
    expect(retry.methods.destroy).not.toHaveBeenCalled();

    await render(null);
    expect(failedAttempt.methods.destroy).toHaveBeenCalledTimes(1);
    expect(retry.methods.destroy).toHaveBeenCalledTimes(1);
    expect(retry.agreement.destroy).toHaveBeenCalledTimes(1);
  });

  it('destroys a handle that resolves after unmount without touching the restarted widget', async () => {
    const older = widgetFixture();
    const newer = widgetFixture();
    const methods = deferred<typeof older.methods>();
    older.widgets.renderPaymentMethods.mockReturnValueOnce(methods.promise);
    sdk.load.mockResolvedValueOnce(older.sdkInstance).mockResolvedValueOnce(newer.sdkInstance);
    fetchMock.mockImplementation(async () => reply(prepared));

    const payment = <PaymentView orderId="42" clientKey={syntheticKey} />;
    await render(payment);
    expect(older.widgets.renderPaymentMethods).toHaveBeenCalledTimes(1);
    expect(older.widgets.renderAgreement).toHaveBeenCalledTimes(1);
    expect(button(t.pay).disabled).toBe(true);

    await render(null);
    expect(older.agreement.destroy).toHaveBeenCalledTimes(1);
    expect(older.methods.destroy).not.toHaveBeenCalled();
    await render(payment);
    expect(button(t.pay).disabled).toBe(false);

    await act(async () => methods.resolve(older.methods));
    expect(older.methods.destroy).toHaveBeenCalledTimes(1);
    expect(older.agreement.destroy).toHaveBeenCalledTimes(1);
    expect(newer.methods.destroy).not.toHaveBeenCalled();
    expect(newer.agreement.destroy).not.toHaveBeenCalled();
    await act(async () => button(t.pay).click());
    expect(newer.widgets.requestPayment).toHaveBeenCalledTimes(1);
    expect(older.widgets.requestPayment).not.toHaveBeenCalled();
  });

  it('confirms once in StrictMode, only polls UNKNOWN, and reuses the attempt key after a remount', async () => {
    vi.useFakeTimers();
    fetchMock.mockImplementation(async () => reply(paymentResponse('UNKNOWN')));

    await render(
      <StrictMode>
        <PaymentResult result={result} returnPath={returnPath} />
      </StrictMode>,
    );
    expect(container.textContent).toContain(t.pending);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const initialKey = new Headers(fetchMock.mock.calls[0]![1]?.headers).get('Idempotency-Key');
    expect(initialKey).toMatch(/^[a-f0-9-]{36}$/i);

    for (const delay of POLL_DELAYS_SEC) {
      await act(async () => vi.advanceTimersByTimeAsync(delay * 1000));
    }
    expect(container.textContent).toContain(t.pendingLong);
    expect(container.textContent).not.toContain(t.payAgain);
    expect(container.querySelector('a[href="/mypage/orders/42"]')).not.toBeNull();
    expect(JSON.parse(String(fetchMock.mock.calls[0]?.[1]?.body))).toEqual(result.confirm);
    expect(fetchMock.mock.calls.map(([path, init]) => [path, requestMethod(init)])).toEqual([
      [PAYMENT_CONFIRM_PATH, 'POST'],
      ...POLL_DELAYS_SEC.map(() => [`${PAYMENTS_PATH}/${prepared.paymentId}`, 'GET']),
    ]);

    await act(async () => button(t.checkAgain).click());
    await act(async () => vi.advanceTimersByTimeAsync(POLL_DELAYS_SEC[0] * 1000));
    const [recheckPath, recheckInit] = fetchMock.mock.calls.at(-1)!;
    expect([recheckPath, requestMethod(recheckInit)]).toEqual([
      `${PAYMENTS_PATH}/${prepared.paymentId}`,
      'GET',
    ]);

    await render(null);
    fetchMock.mockResolvedValueOnce(reply(paymentResponse('DONE')));
    await render(
      <StrictMode>
        <PaymentResult result={result} returnPath={returnPath} />
      </StrictMode>,
    );
    expect(container.textContent).toContain(t.done);
    const confirms = fetchMock.mock.calls.filter(([, init]) => requestMethod(init) === 'POST');
    expect(confirms).toHaveLength(2);
    expect(new Headers(confirms[1]![1]?.headers).get('Idempotency-Key')).toBe(initialKey);
  });

  it('shows sign-in after confirm 401 without giving a new payment action', async () => {
    fetchMock.mockResolvedValueOnce(reply(null, 401, 'AUTH_001'));
    await render(<PaymentResult result={result} returnPath={returnPath} />);
    const hrefs = [...container.querySelectorAll('a')].map((link) => link.getAttribute('href'));
    expect(hrefs).toContain('/login?next=' + encodeURIComponent(returnPath));
    expect(container.textContent).not.toContain(t.payAgain);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('returns to the server order after a status lookup 401 without confirming again', async () => {
    vi.useFakeTimers();
    fetchMock
      .mockResolvedValueOnce(reply(paymentResponse('UNKNOWN')))
      .mockResolvedValueOnce(reply(null, 401, 'SECURITY_001'));
    await render(<PaymentResult result={{ ...result, orderId: '84' }} returnPath={returnPath} />);
    await act(async () => vi.advanceTimersByTimeAsync(POLL_DELAYS_SEC[0] * 1000));
    const login = container.querySelector('a')?.getAttribute('href');
    expect(login).toBe('/login?next=' + encodeURIComponent('/mypage/orders/42'));

    await act(async () => vi.runOnlyPendingTimersAsync());
    expect(fetchMock.mock.calls.map(([path, init]) => [path, requestMethod(init)])).toEqual([
      [PAYMENT_CONFIRM_PATH, 'POST'],
      [`${PAYMENTS_PATH}/${prepared.paymentId}`, 'GET'],
    ]);
  });

  it('waits for a manual confirmation after a connection failure and reuses the attempt key', async () => {
    vi.useFakeTimers();
    fetchMock
      .mockResolvedValueOnce(reply(null, 503, 'PAYMENT_010'))
      .mockResolvedValueOnce(reply(paymentResponse('DONE')));

    await render(<PaymentResult result={result} returnPath={returnPath} />);

    expect(container.querySelector('[role="alert"]')?.textContent).toBe(
      t.confirmErrors.PAYMENT_010,
    );
    expect(container.textContent).not.toContain(t.payAgain);
    const recheck = button(t.checkAgain);
    expect(recheck.disabled).toBe(true);

    await act(async () => vi.advanceTimersByTimeAsync(PAYMENT_RETRY_AFTER_SEC * 1000 - 1));
    expect(recheck.disabled).toBe(true);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    await act(async () => vi.advanceTimersByTimeAsync(1));
    expect(recheck.disabled).toBe(false);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    await act(async () => recheck.click());

    expect(container.textContent).toContain(t.done);
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([
      PAYMENT_CONFIRM_PATH,
      PAYMENT_CONFIRM_PATH,
    ]);
    const keys = fetchMock.mock.calls.map(([, init]) => {
      expect(requestMethod(init)).toBe('POST');
      expect(JSON.parse(String(init?.body))).toEqual(result.confirm);
      return new Headers(init?.headers).get('Idempotency-Key');
    });
    expect(keys[0]).toMatch(/^[a-f0-9-]{36}$/i);
    expect(keys[1]).toBe(keys[0]);
  });

  it('shows an invalid success return without confirming or mounting the SDK', async () => {
    await render(<PaymentResult result={null} returnPath="/cart" />);

    expect(container.querySelector('[role="alert"]')?.textContent).toBe(t.invalidReturn);
    expect(container.querySelector('a[href="/cart"]')).not.toBeNull();
    expect(fetchMock).not.toHaveBeenCalled();
    expect(sdk.load).not.toHaveBeenCalled();
  });

  it.each([
    { code: 'PAY_PROCESS_CANCELED', message: t.failCanceled },
    { code: 'REJECT_CARD_COMPANY', message: t.failGeneric },
  ])(
    'returns to the original order on $code without a confirmation or SDK call',
    async ({ code, message }) => {
      const failure = readFailReturn({ code, order: '42', message: 'Synthetic provider detail' });
      await render(<PaymentFailed failure={failure} />);

      expect(container.querySelector('[role="alert"]')?.textContent).toBe(message);
      expect(container.querySelector('a[href="/checkout/payment?orderId=42"]')).not.toBeNull();
      expect(fetchMock).not.toHaveBeenCalled();
      expect(sdk.load).not.toHaveBeenCalled();
    },
  );
});

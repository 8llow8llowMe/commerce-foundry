// @vitest-environment jsdom
import { formatMoney, type Money } from '@cf/api-client';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { rateLimitText } from '@/lib/auth/rate-limit';
import { ko } from '@/lib/i18n/dictionaries/ko';
import type { OrderDetail as Order } from '@/lib/orders/history';
import { OrderDetail } from './OrderDetail';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const t = ko.orders;
const pc = t.partialCancellation;
const orderPath = '/api/v1/orders/42';
const claimPath = `${orderPath}/claims`;
const requestPath = `${orderPath}/partial-cancellations`;
const quotePath = `${requestPath}/quotes`;
const orderItemId = '9223372036854775807';
const money = (amount: number): Money => ({ amount, currency: 'KRW' });
const paid = { code: 'PAID', name: '결제 완료', description: '' };
const pending = { code: 'CANCEL_REQUESTED', name: '취소 요청', description: '' };
const order: Order = {
  orderId: '42',
  status: paid,
  cancelable: true,
  partialCancelable: true,
  paymentDueAt: '2026-11-02T01:30:00Z',
  createdAt: '2026-11-02T00:55:00Z',
  currency: 'KRW',
  items: [
    {
      orderItemId,
      skuId: '9001',
      productId: '1001',
      productName: '셔츠',
      optionName: '',
      unitPrice: money(12000),
      quantity: 3,
      canceledQuantity: 1,
      lineAmount: money(36000),
      customOrder: false,
      customOptions: [],
    },
  ],
  amounts: { itemsAmount: money(36000), shippingFee: money(3000), totalAmount: money(39000) },
  shipping: {
    scope: 'DOMESTIC',
    baseFee: money(3000),
    freeShippingApplied: false,
    remoteAreaSurcharge: money(0),
    remoteAreaName: null,
    freeShippingThreshold: null,
    weightFee: null,
    shippingZoneName: null,
  },
  shippingAddress: {
    recipientName: '테스트',
    recipientPhone: '01000000000',
    countryCode: 'KR',
    postalCode: '00000',
    addressLine1: '테스트로 1',
    addressLine2: null,
    city: null,
    stateProvince: null,
    deliveryMemo: null,
  },
};
const makeQuote = (amount: number) => ({
  orderId: '42',
  items: [{ orderItemId, quantity: 1 }],
  refund: {
    itemsAmount: money(12000),
    shippingFeeRefund: money(0),
    shippingFeeRecharge: money(3000),
    refundAmount: money(amount),
  },
});

const envelope = (dataBody: unknown, status = 200, resultCode: string | null = null) =>
  Response.json({ dataHeader: { success: !resultCode, resultCode }, dataBody }, { status });

let container: HTMLDivElement;
let root: Root;
let latest: Order;
let failDetail: boolean;
let quoteAmount: number;
let quoteRejected: boolean;
let accept: () => Promise<Response>;
let readClaimList: () => Promise<Response>;
let fetchMock: ReturnType<typeof vi.fn<typeof fetch>>;

function button(name: string) {
  return Array.from(container.querySelectorAll('button')).find(
    (candidate) => candidate.textContent === name,
  );
}

async function click(name: string, twice = false) {
  const target = button(name);
  expect(target).toBeDefined();
  await act(async () => {
    target?.click();
    if (twice) target?.click();
  });
}

function history(path: string) {
  return fetchMock.mock.calls.filter(([request]) => request === path);
}

function posted(path: string, index = 0) {
  const [, options] = history(path)[index]!;
  return {
    key: new Headers(options?.headers).get('idempotency-key'),
    body: JSON.parse(String(options?.body)),
  };
}

async function renderOrder() {
  await act(async () => root.render(<OrderDetail orderId="42" />));
}

async function selectItems() {
  await click(pc.open);
  expect(document.activeElement?.textContent).toBe(pc.selectTitle);
  const select = container.querySelector<HTMLSelectElement>('select');
  expect(Array.from(select?.options ?? [], (option) => option.value)).toEqual(['0', '1', '2']);
  await act(async () => {
    if (!select) throw new Error('Missing quantity selector');
    select.value = '1';
    select.dispatchEvent(new Event('change', { bubbles: true }));
    container.querySelector<HTMLInputElement>('input[type="radio"]')?.click();
  });
  expect(history(quotePath)).toHaveLength(0);
}

beforeEach(() => {
  latest = order;
  failDetail = false;
  quoteAmount = 9000;
  quoteRejected = false;
  accept = () => Promise.resolve(envelope({ orderStatus: paid }, 201));
  readClaimList = () => Promise.resolve(envelope([]));
  fetchMock = vi.fn(async (request) => {
    if (request === orderPath)
      return failDetail ? envelope(null, 503, 'GATEWAY_002') : envelope(latest);
    if (request === claimPath) return readClaimList();
    if (request === quotePath) {
      return quoteRejected ? envelope(null, 409, 'ORDER_025') : envelope(makeQuote(quoteAmount));
    }
    if (request === requestPath) return accept();
    if (request === '/api/v1/deliveries?orderId=42') return envelope(null);
    throw new Error(`Unexpected path: ${String(request)}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

describe('주문 상세 일부 취소', () => {
  it.each([
    { partialCancelable: false },
    { partialCancelable: undefined },
    { status: { code: 'CANCELED', name: '취소 완료', description: '' } },
  ])('비활성 플래그나 결제 완료가 아닌 주문에서 버튼을 숨긴다 (%o)', async (patch) => {
    latest = { ...order, ...patch };
    await renderOrder();
    expect(button(pc.open)).toBeUndefined();
  });

  it('한 번만 미리 보고 동일 키와 본문을 재전송하며 200 재생 후 상세와 클레임을 읽는다', async () => {
    accept = vi
      .fn()
      .mockRejectedValueOnce(new TypeError('connection lost'))
      .mockResolvedValueOnce(envelope(null, 409, 'ORDER_025'))
      .mockResolvedValueOnce(envelope(null, 503, 'ORDER_036'))
      .mockImplementation(async () => {
        latest = { ...order, status: pending, cancelable: false, partialCancelable: false };
        return envelope({ orderStatus: pending });
      });
    await renderOrder();
    await selectItems();
    await click(pc.quote, true);
    expect(history(quotePath)).toHaveLength(1);
    expect(posted(quotePath)).toEqual({
      key: null,
      body: { items: [{ orderItemId, quantity: 1 }] },
    });
    expect(document.activeElement?.textContent).toBe(pc.confirmTitle);
    expect(container.textContent).toContain(formatMoney(money(9000), 'ko'));

    await click(pc.submit, true);
    expect(history(requestPath)).toHaveLength(1);
    const submitted = posted(requestPath);
    expect(submitted.key).toMatch(/^[\da-f-]{36}$/i);
    expect(submitted.body).toEqual({
      reason: 'CHANGE_OF_MIND',
      items: [{ orderItemId, quantity: 1 }],
      expectedRefundAmount: money(9000),
    });
    expect(container.textContent).toContain(pc.unknown);
    expect(button(pc.edit)).toBeUndefined();
    expect(button(t.cancelClose)).toBeUndefined();
    expect(button(t.cancel)).toBeUndefined();

    await click(pc.retry);
    expect(container.textContent).toContain(pc.errors.ORDER_025);
    await click(pc.retry);
    expect(container.textContent).toContain(pc.errors.ORDER_036);
    await click(pc.retry);
    expect(container.textContent).toContain(pc.processing);
    expect(history(requestPath)).toHaveLength(4);
    for (let index = 1; index < 4; index++) expect(posted(requestPath, index)).toEqual(submitted);
    expect(history(orderPath)).toHaveLength(4);
    expect(history(claimPath)).toHaveLength(4);
    expect(button(pc.open)).toBeUndefined();
  });

  it('미확정 접수 재시도가 요청 제한에 걸리면 대기 후 같은 키와 본문을 보낸다', async () => {
    accept = vi
      .fn()
      .mockRejectedValueOnce(new TypeError('connection lost'))
      .mockResolvedValueOnce(
        Response.json(
          { dataHeader: { success: false, resultCode: 'GATEWAY_006' }, dataBody: null },
          { status: 429, headers: { 'Retry-After': '1' } },
        ),
      )
      .mockResolvedValueOnce(envelope({ orderStatus: paid }));
    await renderOrder();
    await selectItems();
    await click(pc.quote);
    await click(pc.submit);

    vi.useFakeTimers();
    await click(pc.retry);
    expect(button(pc.retry)?.disabled).toBe(true);
    expect(button(pc.edit)).toBeUndefined();
    expect(container.textContent).toContain(rateLimitText('GATEWAY_006', 1, ko.auth));
    await click(pc.retry);
    expect(history(requestPath)).toHaveLength(2);

    await act(async () => vi.advanceTimersByTimeAsync(1000));
    await click(pc.retry);
    expect(history(requestPath)).toHaveLength(3);
    expect(posted(requestPath, 1)).toEqual(posted(requestPath));
    expect(posted(requestPath, 2)).toEqual(posted(requestPath));
  });

  it.each([
    { status: 429, code: 'GATEWAY_006' },
    { status: 503, code: 'ORDER_035' },
  ])(
    '첫 접수가 $code로 거절되면 편집과 닫기를 허용하고 같은 확인에는 키를 유지한다',
    async ({ status, code }) => {
      accept = vi
        .fn()
        .mockResolvedValueOnce(
          Response.json(
            { dataHeader: { success: false, resultCode: code }, dataBody: null },
            { status, headers: { 'Retry-After': '1' } },
          ),
        )
        .mockResolvedValueOnce(envelope({ orderStatus: paid }, 201));
      await renderOrder();
      await selectItems();
      await click(pc.quote);
      if (status === 429) vi.useFakeTimers();
      await click(pc.submit);
      expect(button(pc.edit)?.disabled).toBe(false);
      expect(button(t.cancelClose)?.disabled).toBe(false);
      expect(button(pc.retry)).toBeUndefined();
      if (status === 429) {
        expect(button(pc.submit)?.disabled).toBe(true);
        await act(async () => vi.advanceTimersByTimeAsync(1000));
      }
      await click(pc.submit);
      expect(posted(requestPath, 1)).toEqual(posted(requestPath));
    },
  );

  it('미확정 접수 재시도 중 로그인이 만료되면 같은 키를 유지하도록 안내한다', async () => {
    accept = vi
      .fn()
      .mockRejectedValueOnce(new TypeError('connection lost'))
      .mockResolvedValueOnce(envelope(null, 401, 'AUTH_001'))
      .mockResolvedValueOnce(envelope({ orderStatus: paid }));
    await renderOrder();
    await selectItems();
    await click(pc.quote);
    await click(pc.submit);
    await click(pc.retry);
    expect(container.textContent).toContain(pc.signInToRetry);
    expect(button(pc.edit)).toBeUndefined();
    expect(button(t.cancelClose)).toBeUndefined();
    await click(pc.retry);
    expect(posted(requestPath, 2)).toEqual(posted(requestPath));
  });

  it('미리보기 경합 뒤 남은 수량이 0인 숨은 선택을 정리한다', async () => {
    const first = order.items[0]!;
    const second = { ...first, orderItemId: '83', productName: '바지' };
    latest = { ...order, items: [first, second] };
    await renderOrder();
    await selectItems();
    quoteRejected = true;
    latest = { ...order, items: [{ ...first, canceledQuantity: first.quantity }, second] };
    await click(pc.quote);
    expect(container.textContent).toContain(pc.quoteConflict);

    const remaining = Array.from(container.querySelectorAll<HTMLSelectElement>('select'));
    expect(remaining).toHaveLength(1);
    expect(remaining[0]?.getAttribute('aria-label')).toBe('바지 취소 수량');
    await act(async () => {
      const select = remaining[0]!;
      select.value = '1';
      select.dispatchEvent(new Event('change', { bubbles: true }));
    });
    quoteRejected = false;
    await click(pc.quote);
    expect(posted(quotePath, 1).body).toEqual({ items: [{ orderItemId: '83', quantity: 1 }] });
  });

  it('선택과 확인에서 주문 상품의 맞춤 값과 같은 이름의 항목을 구분한다', async () => {
    const first = { ...order.items[0]!, customOptions: [{ fieldKey: '각인', value: '가' }] };
    const second = {
      ...first,
      orderItemId: '83',
      customOptions: [{ fieldKey: '각인', value: '나' }],
    };
    const third = { ...first, orderItemId: '84' };
    latest = { ...order, items: [first, second, third] };
    await renderOrder();
    await selectItems();
    expect(
      Array.from(container.querySelectorAll('select'), (select) =>
        select.getAttribute('aria-label'),
      ),
    ).toEqual([
      '셔츠 · 각인: 가 (주문 항목 1) 취소 수량',
      '셔츠 · 각인: 나 취소 수량',
      '셔츠 · 각인: 가 (주문 항목 3) 취소 수량',
    ]);
    await click(pc.quote);
    const confirmation = Array.from(container.querySelectorAll('h2'))
      .find((heading) => heading.textContent === pc.confirmTitle)
      ?.closest('section');
    expect(confirmation?.textContent).toContain('셔츠 · 각인: 가 (주문 항목 1)');
    expect(confirmation?.textContent).not.toContain(orderItemId);
  });

  it('접수 전에 시작한 클레임 조회가 접수 뒤에 읽은 내역을 덮지 않는다', async () => {
    let resolveInitial!: (response: Response) => void;
    const initial = new Promise<Response>((resolve) => {
      resolveInitial = resolve;
    });
    readClaimList = vi
      .fn()
      .mockReturnValueOnce(initial)
      .mockResolvedValueOnce(
        envelope([
          {
            claimId: '12',
            type: { code: 'CANCELLATION', name: '취소' },
            status: { code: 'COMPLETED', name: '완료' },
            expectedRefund: money(9000),
            requestedAt: '2026-11-02T00:59:00Z',
            items: [
              { orderItemId, quantity: 1, reason: { code: 'CHANGE_OF_MIND', name: '단순 변심' } },
            ],
          },
        ]),
      );
    await renderOrder();
    await selectItems();
    await click(pc.quote);
    await click(pc.submit);
    expect(container.querySelector('#order-claims')).not.toBeNull();

    await act(async () => resolveInitial(envelope([])));
    expect(container.querySelector('#order-claims')).not.toBeNull();
  });

  it('환불 금액이 바뀌면 새 금액의 확인과 새 키가 필요하다', async () => {
    accept = vi
      .fn()
      .mockResolvedValueOnce(envelope(null, 409, 'ORDER_051'))
      .mockResolvedValueOnce(envelope({ orderStatus: paid }, 201));
    await renderOrder();
    await selectItems();
    await click(pc.quote);
    await click(pc.submit);

    expect(container.textContent).toContain(pc.errors.ORDER_051);
    expect(button(pc.submit)).toBeUndefined();
    expect(history(quotePath)).toHaveLength(1);
    quoteAmount = 8500;
    await click(pc.quote);
    expect(history(quotePath)).toHaveLength(2);
    await click(pc.submit);
    expect(posted(requestPath, 1).key).not.toBe(posted(requestPath).key);
    expect(posted(requestPath, 1).body.expectedRefundAmount).toEqual(money(8500));
    expect(container.textContent).toContain(pc.accepted);
  });

  it('접수는 성공했지만 상세 재조회가 실패하면 접수 안내를 유지하고 새 시도를 막는다', async () => {
    accept = async () => {
      failDetail = true;
      return envelope({ orderStatus: paid }, 201);
    };
    await renderOrder();
    await selectItems();
    await click(pc.quote);
    await click(pc.submit);

    expect(container.textContent).toContain(pc.accepted);
    expect(container.textContent).toContain(pc.refreshFailed);
    expect(button(pc.open)).toBeUndefined();
    expect(button(t.cancel)).toBeUndefined();
    expect(history(claimPath)).toHaveLength(2);

    failDetail = false;
    latest = { ...order, partialCancelable: false };
    await click(t.cancelRecheck);
    expect(container.textContent).toContain(pc.accepted);
    expect(container.textContent).not.toContain(pc.refreshFailed);
    expect(history(requestPath)).toHaveLength(1);
    expect(history(orderPath)).toHaveLength(3);
    expect(history(claimPath)).toHaveLength(3);
  });
});

import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { DEFAULT_QUERY } from '@/lib/payment/query';
import type { PaymentListItem } from '@/lib/payment/types';
import { helpTopicFor } from '@/lib/tour/tours';
import { PaymentFilters } from './PaymentFilters';
import { orderSyncLabel, PaymentTable } from './PaymentTable';

vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn() }) }));

const payment = (overrides: Partial<PaymentListItem> = {}): PaymentListItem => ({
  paymentId: '4611686018427387910',
  orderId: '4611686018427387904',
  status: { code: 'UNKNOWN', name: '결제 확인 중', description: '결제 확인 중 설명' },
  amount: { amount: 93000, currency: 'KRW' },
  method: null,
  unknownReason: { code: 'TIMEOUT', name: '승인 응답 시간 초과', description: '시간 초과 설명' },
  orderSynced: false,
  orderSyncFailureCode: null,
  createdAt: '2026-11-01T01:00:00Z',
  updatedAt: '2026-11-01T01:00:05Z',
  approvalStartedAt: '2026-11-01T01:00:01Z',
  approvedAt: null,
  ...overrides,
});

it('서버가 집계한 두 외부 환불 금액을 원금과 별도로 표시한다', () => {
  const html = renderToStaticMarkup(
    <PaymentTable
      payments={[
        payment({
          amount: { amount: 9300, currency: 'USD' },
          externalRefund: {
            pgAmount: { amount: 1234, currency: 'USD' },
            offPgAmount: { amount: 0, currency: 'USD' },
          },
        }),
      ]}
    />,
  );
  expect(html).toContain('외부 확인 환불');
  expect(html).toContain('환불만 집계합니다');
  expect(html).toContain('$93.00');
  expect(html).toContain('$12.34');
  expect(html).toContain('$0.00');
});

it.each([undefined, null])(
  '외부 환불 정보가 %s이면 환불 금액을 만들어 표시하지 않는다',
  (externalRefund) => {
    const html = renderToStaticMarkup(<PaymentTable payments={[payment({ externalRefund })]} />);
    expect(html).not.toContain('<dt>결제사</dt>');
    expect(html).not.toContain('<dt>결제사 밖</dt>');
  },
);

describe('결제사 대조 없음 표시(#879)', () => {
  const krw = (amount: number) => ({ amount, currency: 'KRW' as const });
  const render = (unreconciledOffPgAmount?: { amount: number; currency: 'KRW' } | null) =>
    renderToStaticMarkup(
      <PaymentTable
        payments={[
          payment({
            externalRefund: {
              pgAmount: krw(0),
              offPgAmount: krw(7000),
              ...(unreconciledOffPgAmount === undefined ? {} : { unreconciledOffPgAmount }),
            },
          }),
        ]}
      />,
    );

  it('0보다 크면 결제사 밖 금액에 더하지 않고 그중 몫으로 보인다', () => {
    const html = render(krw(3000));
    expect(html).toContain('그중 결제사 대조 없음 3,000원');
    expect(html).toContain('7,000원');
    expect(html).not.toContain('10,000원');
  });

  it('외화 몫은 결제 통화로 보인다', () => {
    const usd = (amount: number) => ({ amount, currency: 'USD' as const });
    const html = renderToStaticMarkup(
      <PaymentTable
        payments={[
          payment({
            externalRefund: {
              pgAmount: usd(0),
              offPgAmount: usd(1234),
              unreconciledOffPgAmount: usd(234),
            },
          }),
        ]}
      />,
    );
    expect(html).toContain('$12.34');
    expect(html).toContain('그중 결제사 대조 없음 $2.34');
  });

  it.each([
    ['0원', krw(0)],
    ['null', null],
    ['칸 없음', undefined],
  ])('%s이면 표시하지 않는다', (_, amount) => {
    const html = render(amount);
    expect(html).toContain('7,000원');
    expect(html).not.toContain('결제사 대조 없음');
  });
});

describe('PaymentTable', () => {
  it('주문 상세 링크 · 서버 상태 name · 미확정 사유 · formatMoney 원금 · 회신 상태를 보인다', () => {
    const html = renderToStaticMarkup(<PaymentTable payments={[payment()]} />);
    expect(html).toContain('href="/orders/4611686018427387904"');
    expect(html).toContain('4611686018427387910');
    expect(html).toContain('>결제 확인 중<');
    expect(html).toContain('title="결제 확인 중 설명"');
    expect(html).toContain('사유: 승인 응답 시간 초과');
    expect(html).toContain('93,000원');
    expect(html).toContain('>미수신<');
    // 승인 전이라 수단 · 완료 시각이 없다
    expect(html).toContain('—');
  });

  it('결제 확인 중 원금의 큰 USD 센트 값을 정확히 표시한다', () => {
    const html = renderToStaticMarkup(
      <PaymentTable
        payments={[payment({ amount: { amount: Number.MAX_SAFE_INTEGER, currency: 'USD' } })]}
      />,
    );
    expect(html).toContain('>결제 확인 중<');
    expect(html).toContain('$90,071,992,547,409.91');
  });

  it('수단 · USD 금액을 서버 값 그대로 보이고 사유가 없으면 그 줄을 뺀다', () => {
    const html = renderToStaticMarkup(
      <PaymentTable
        payments={[
          payment({
            status: { code: 'DONE', name: '결제 완료', description: '' },
            method: { code: 'CARD', name: '카드', description: '카드 설명' },
            amount: { amount: 8950, currency: 'USD' },
            unknownReason: null,
            orderSynced: true,
            approvedAt: '2026-11-01T01:00:03Z',
          }),
        ]}
      />,
    );
    expect(html).toContain('>카드<');
    expect(html).toContain('$89.50');
    expect(html).not.toContain('사유:');
    expect(html).toContain('>수신<');
  });
});

it('안전 정수 밖의 USD를 큰 센트 표시 분기로 우회하지 않는다', () => {
  expect(() =>
    renderToStaticMarkup(
      <PaymentTable
        payments={[payment({ amount: { amount: Number.MAX_SAFE_INTEGER + 1, currency: 'USD' } })]}
      />,
    ),
  ).toThrow(/최소 화폐 단위 정수/);
});

describe('orderSyncLabel', () => {
  it('수신 · 거절(코드) · 미수신을 가른다', () => {
    expect(orderSyncLabel(payment({ orderSynced: true }))).toBe('수신');
    expect(orderSyncLabel(payment({ orderSyncFailureCode: 'ORDER_020' }))).toBe('거절(ORDER_020)');
    expect(orderSyncLabel(payment())).toBe('미수신');
  });
});

describe('PaymentFilters', () => {
  it('환불 이력 조건을 제공하고, UNKNOWN 바로가기를 표시한다', () => {
    const html = renderToStaticMarkup(
      <PaymentFilters query={{ ...DEFAULT_QUERY, status: 'UNKNOWN' }} />,
    );
    expect(html).toContain('value="UNKNOWN"');
    expect(html).toContain('value="REFUND_FAILED">취소거절 이력');
    expect(html).toContain('value="EXTERNAL_REFUNDED">외부 환불 확인');
    expect(html).toMatch(/aria-current="page"[^>]*href="\/payments\?status=UNKNOWN"/);
    expect(html.match(/aria-current/g)).toHaveLength(1);
    expect(html).toContain('href="/payments?status=DONE&amp;orderSynced=false"');
    expect(html).toContain('조건 초기화');
  });

  it('조건이 없으면 초기화를 보이지 않는다', () => {
    const html = renderToStaticMarkup(<PaymentFilters query={DEFAULT_QUERY} />);
    expect(html).not.toContain('조건 초기화');
    expect(html).not.toContain('aria-current');
  });
});

describe('결제 확인 투어 앵커(#228 payments-v1)', () => {
  it('조건 · 표가 투어가 가리키는 앵커를 단다', () => {
    const targets = helpTopicFor('/payments').tour?.steps.flatMap((step) => step.target ?? []);
    expect(targets).toEqual(['payment-filters', 'payment-table']);
    expect(renderToStaticMarkup(<PaymentFilters query={DEFAULT_QUERY} />)).toContain(
      'data-tour="payment-filters"',
    );
    expect(renderToStaticMarkup(<PaymentTable payments={[payment()]} />)).toContain(
      'data-tour="payment-table"',
    );
  });
});

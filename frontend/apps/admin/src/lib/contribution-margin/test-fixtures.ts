// 합성 값만 쓴다. 실제 사업자 · 고객 · 주문 정보가 아니다.

export const MARGIN_REPORT_ID = '4611686018427387950';
export const MARGIN_PRODUCT_ID = '4611686018427387951';
export const MARGIN_OTHER_PRODUCT_ID = '4611686018427387952';

const meta = (code: string, name: string, description: string) => ({ code, name, description });

export const COMPLETE = meta('COMPLETE', '확정', '필요한 비용이 모두 확인됐습니다.');
export const ESTIMATED = meta('ESTIMATED', '잠정', '잠정 수수료를 포함한 금액입니다.');
export const INCOMPLETE = meta(
  'INCOMPLETE',
  '미완성',
  '확인되지 않은 비용이 있어 공헌이익을 표시하지 않습니다.',
);
export const GOODS_COST_MISSING = meta(
  'GOODS_COST_MISSING',
  '상품 원가 누락',
  '해당 비용의 확정 근거를 확인할 수 없습니다.',
);
export const FEE_PROVISIONAL = meta(
  'FEE_PROVISIONAL',
  '잠정 수수료',
  '조회 시점의 수수료이며 아직 확정되지 않았습니다.',
);

type Amounts = {
  sales: number;
  goods: number;
  packaging: number;
  fee: number;
  unallocated: number;
  shipping: number;
  returnDeduction: number;
  margin: number | null;
};

export function evidence(
  currency: 'KRW' | 'USD',
  amounts: Amounts,
  status = COMPLETE,
  reasons: ReturnType<typeof meta>[] = [],
) {
  const money = (amount: number) => ({ amount, currency });
  return {
    merchandiseNetSales: money(amounts.sales),
    knownGoodsCost: money(amounts.goods),
    knownPackagingCost: money(amounts.packaging),
    knownNetPaymentFee: money(amounts.fee),
    unallocatedPaymentFee: money(amounts.unallocated),
    netShippingRevenue: money(amounts.shipping),
    returnDeductionRevenue: money(amounts.returnDeduction),
    contributionMargin: amounts.margin === null ? null : money(amounts.margin),
    status,
    reasons,
  };
}

const krwTotals = {
  sales: 120000,
  goods: 40000,
  packaging: 3000,
  fee: 3960,
  unallocated: 160,
  shipping: 7000,
  returnDeduction: 2500,
  margin: 73040,
};

const usdTotals = {
  sales: 8950,
  goods: 3000,
  packaging: 125,
  fee: -45,
  unallocated: 0,
  shipping: 1500,
  returnDeduction: 0,
  margin: null,
};

/** 원화 · 달러 두 통화의 성공 리포트. 달러는 원가 누락으로 미완성이다 */
export function marginReport() {
  return {
    reportId: MARGIN_REPORT_ID,
    definitionVersion: 1,
    generatedAt: '2026-12-01T01:30:00Z',
    from: '2026-11-01T00:00:00Z',
    to: '2026-12-01T00:00:00Z',
    currency: null as 'KRW' | 'USD' | null,
    currencies: [
      {
        currency: 'KRW',
        totals: evidence('KRW', krwTotals),
        salesRanking: [
          {
            rank: 1,
            productId: MARGIN_PRODUCT_ID,
            totals: evidence('KRW', { ...krwTotals, unallocated: 0, margin: 73200 }),
          },
          {
            rank: 2,
            productId: MARGIN_OTHER_PRODUCT_ID,
            totals: evidence(
              'KRW',
              { ...krwTotals, sales: 30000, unallocated: 0, margin: 21000 },
              ESTIMATED,
              [FEE_PROVISIONAL],
            ),
          },
        ],
        marginRanking: [
          {
            rank: 1,
            productId: MARGIN_PRODUCT_ID,
            totals: evidence('KRW', { ...krwTotals, unallocated: 0, margin: 73200 }),
          },
        ],
      },
      {
        currency: 'USD',
        totals: evidence('USD', usdTotals, INCOMPLETE, [GOODS_COST_MISSING]),
        salesRanking: [
          {
            rank: 1,
            productId: MARGIN_OTHER_PRODUCT_ID,
            totals: evidence('USD', usdTotals, INCOMPLETE, [GOODS_COST_MISSING]),
          },
        ],
        marginRanking: [],
      },
    ],
    notices: [
      '광고비·고정비·실제 택배비·판매자 부담 반품 배송비는 집계에서 제외됩니다.',
      '공헌이익은 회계 순이익과 다른 지표입니다.',
    ],
  };
}

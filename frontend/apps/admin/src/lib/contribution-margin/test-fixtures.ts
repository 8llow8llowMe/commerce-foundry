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

export const FEE_NOT_ALLOCATED = meta(
  'FEE_NOT_ALLOCATED',
  '수수료 미배분',
  '배부할 상품 금액이 없어 주문·통화 합계에만 수수료가 포함됩니다.',
);

// 공헌이익 = 순매출 − 원가 − 포장비 − 순수수료. 노출 상품의 순매출 · 원가 · 포장비 합은 통화 합계를 넘지 않는다.

// 원화 합계: 120,000 − 40,000 − 3,000 − 3,800 = 73,200 (잠정 수수료가 있어 잠정)
const krwTotals = {
  sales: 120000,
  goods: 40000,
  packaging: 3000,
  fee: 3800,
  unallocated: 0,
  shipping: 7000,
  returnDeduction: 2500,
  margin: 73200,
};

// 1위 상품(확정): 80,000 − 28,000 − 2,000 − 2,560 = 47,440
const krwFirst = {
  sales: 80000,
  goods: 28000,
  packaging: 2000,
  fee: 2560,
  unallocated: 0,
  shipping: 0,
  returnDeduction: 0,
  margin: 47440,
};

// 2위 상품(잠정): 30,000 − 9,000 − 800 − 960 = 19,240
const krwSecond = {
  sales: 30000,
  goods: 9000,
  packaging: 800,
  fee: 960,
  unallocated: 0,
  shipping: 0,
  returnDeduction: 0,
  margin: 19240,
};

// 달러 합계(미완성): 원가 누락 · 상품에 나누지 못한 수수료가 있다. 환급이 커서 순수수료가 음수다
const usdTotals = {
  sales: 8950,
  goods: 3000,
  packaging: 125,
  fee: -45,
  unallocated: -10,
  shipping: 1500,
  returnDeduction: 0,
  margin: null,
};

// 달러 1위 상품(미완성)
const usdFirst = { ...usdTotals, fee: -35, unallocated: 0, shipping: 0 };

/** 원화 · 달러 두 통화의 성공 리포트. 원화는 잠정, 달러는 원가 누락으로 미완성이다 */
export function marginReport() {
  return {
    reportId: MARGIN_REPORT_ID,
    definitionVersion: 1,
    generatedAt: '2026-12-01T01:30:00.123456Z',
    from: '2026-11-01T00:00:00Z',
    to: '2026-12-01T00:00:00Z',
    currency: null as 'KRW' | 'USD' | null,
    currencies: [
      {
        currency: 'KRW',
        totals: evidence('KRW', krwTotals, ESTIMATED, [FEE_PROVISIONAL]),
        salesRanking: [
          { rank: 1, productId: MARGIN_PRODUCT_ID, totals: evidence('KRW', krwFirst) },
          {
            rank: 2,
            productId: MARGIN_OTHER_PRODUCT_ID,
            totals: evidence('KRW', krwSecond, ESTIMATED, [FEE_PROVISIONAL]),
          },
        ],
        marginRanking: [
          { rank: 1, productId: MARGIN_PRODUCT_ID, totals: evidence('KRW', krwFirst) },
        ],
      },
      {
        currency: 'USD',
        totals: evidence('USD', usdTotals, INCOMPLETE, [GOODS_COST_MISSING, FEE_NOT_ALLOCATED]),
        salesRanking: [
          {
            rank: 1,
            productId: MARGIN_OTHER_PRODUCT_ID,
            totals: evidence('USD', usdFirst, INCOMPLETE, [GOODS_COST_MISSING]),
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

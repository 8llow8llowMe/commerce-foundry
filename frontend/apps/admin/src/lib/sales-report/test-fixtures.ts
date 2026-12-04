/** 매출 리포트 테스트 픽스처 — 리포트 화면과 홈 핵심 지표(#225)가 같이 쓴다 */
export const SALES_REPORT_ID = '4611686018427387904';
export const SALES_REPORT_JOB_ID = '4611686018427387905';

export const SALES_REPORT_META = {
  reportId: SALES_REPORT_ID,
  periodType: { code: 'WEEKLY', name: '주간', description: '' },
  startDate: '2026-11-16',
  endDate: '2026-11-22',
  source: { code: 'SCHEDULED', name: '정기 생성', description: '' },
  jobId: SALES_REPORT_JOB_ID,
  definitionVersion: 'v1',
  generatedAt: '2026-11-23T22:30:00Z',
};
export const SALES_REPORT_TOTALS = {
  orderCount: 2,
  grossAmount: 12000,
  refundedAmount: 3000,
  netAmount: 9000,
  averageOrderAmount: 6000,
  cancellationOrderCount: 1,
  returnOrderCount: 0,
  cancellationRate: 0.1234,
  returnRate: null,
};
const comparison = {
  previousOrderCount: 1,
  previousGrossAmount: 1000,
  previousNetAmount: 1000,
  orderCount: { difference: 1, rate: 1 },
  grossAmount: { difference: 11000, rate: 11 },
  netAmount: { difference: 8000, rate: 8 },
};

/** 저장된 리포트 `result`(v1) — 원화 · 달러 두 통화 */
export const salesReportResult = () => ({
  periodType: 'WEEKLY',
  startDate: SALES_REPORT_META.startDate,
  endDate: SALES_REPORT_META.endDate,
  previousStartDate: '2026-11-09',
  previousEndDate: '2026-11-15',
  zone: 'Asia/Seoul',
  missingDates: ['2026-11-18'],
  truncatedDates: [],
  previousMissingDateCount: 0,
  sourceDefinitionVersions: ['v1'],
  notices: ['저장 스냅숏 안내'],
  currencies: [
    {
      currency: 'KRW',
      totals: SALES_REPORT_TOTALS,
      comparison,
      shippingScopes: [
        {
          shippingScope: 'DOMESTIC',
          orderCount: 2,
          grossAmount: 12000,
          refundedAmount: 3000,
          netAmount: 9000,
        },
      ],
      categories: [
        {
          rootCategoryId: null,
          rootCategoryName: null,
          classified: false,
          quantity: 3,
          lineAmount: 12000,
        },
      ],
      topProducts: [
        {
          productId: SALES_REPORT_ID,
          productName: '예시 상품',
          rank: 1,
          quantity: 3,
          lineAmount: 12000,
          orderCount: 2,
        },
      ],
      paymentMethods: [{ method: 'CARD', approvalCount: 2, grossApprovedAmount: 12000 }],
    },
    {
      currency: 'USD',
      totals: {
        ...SALES_REPORT_TOTALS,
        grossAmount: 100,
        refundedAmount: 225,
        netAmount: -125,
        averageOrderAmount: null,
      },
      comparison: { ...comparison, netAmount: { difference: -125, rate: null } },
      shippingScopes: [],
      categories: [],
      topProducts: [],
      paymentMethods: [],
    },
  ],
});

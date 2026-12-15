import { describe, expect, it } from 'vitest';
import {
  contributionMarginReportApiPath,
  contributionMarginReportHref,
  isContributionMarginReportId,
  productDetailHref,
} from './query';
import { parseContributionMarginReport } from './report';
import {
  COMPLETE,
  ESTIMATED,
  evidence,
  FEE_PROVISIONAL,
  GOODS_COST_MISSING,
  INCOMPLETE,
  MARGIN_REPORT_ID,
  marginReport,
} from './test-fixtures';

const amounts = {
  sales: 1000,
  goods: 300,
  packaging: 50,
  fee: 30,
  unallocated: 0,
  shipping: 0,
  returnDeduction: 0,
  margin: 620,
};

function single(currency: 'KRW' | 'USD', totals: unknown) {
  return {
    ...marginReport(),
    currency,
    currencies: [{ currency, totals, salesRanking: [], marginRanking: [] }],
  };
}

describe('공헌이익 리포트 경로', () => {
  it('리포트 ID 는 작업 ID 와 같은 Long 범위 양의 정수 문자열만 받는다', () => {
    expect(isContributionMarginReportId(MARGIN_REPORT_ID)).toBe(true);
    expect(isContributionMarginReportId('9223372036854775807')).toBe(true);
    for (const id of ['0', '01', '9223372036854775808', 'abc', '', 42, null]) {
      expect(isContributionMarginReportId(id)).toBe(false);
    }
  });

  it('화면 · API · 상품 상세 경로를 만든다', () => {
    expect(contributionMarginReportHref('7')).toBe('/reports/contribution-margins/7');
    expect(contributionMarginReportApiPath('7')).toBe(
      '/api/v1/admin/reports/contribution-margins/7',
    );
    expect(productDetailHref('8')).toBe('/products/8');
  });
});

describe('parseContributionMarginReport', () => {
  it('원화 · 달러 두 통화와 전체 통화(null) 요청을 읽는다', () => {
    const report = parseContributionMarginReport(marginReport());
    expect(report?.currency).toBeNull();
    expect(report?.currencies.map(({ currency }) => currency)).toEqual(['KRW', 'USD']);
    expect(report?.currencies[0]?.totals.contributionMargin).toEqual({
      amount: 73200,
      currency: 'KRW',
    });
    expect(report?.currencies[0]?.salesRanking).toHaveLength(2);
    expect(report?.notices).toHaveLength(2);
  });

  it('미완성은 공헌이익 null 과 사유를, 잠정은 잠정값을 그대로 둔다', () => {
    const report = parseContributionMarginReport(marginReport());
    const usd = report?.currencies[1]?.totals;
    expect(usd?.status.code).toBe('INCOMPLETE');
    expect(usd?.contributionMargin).toBeNull();
    expect(usd?.reasons.map(({ code }) => code)).toEqual([
      'GOODS_COST_MISSING',
      'FEE_NOT_ALLOCATED',
    ]);

    const estimated = parseContributionMarginReport(
      single('KRW', evidence('KRW', amounts, ESTIMATED)),
    );
    expect(estimated?.currencies[0]?.totals.status.name).toBe('잠정');
    expect(estimated?.currencies[0]?.totals.contributionMargin?.amount).toBe(620);
  });

  it('통화를 정해 요청한 리포트와 빈 통화 목록을 읽는다', () => {
    expect(parseContributionMarginReport(single('USD', evidence('USD', amounts)))?.currency).toBe(
      'USD',
    );
    expect(
      parseContributionMarginReport({ ...marginReport(), currencies: [] })?.currencies,
    ).toEqual([]);
  });

  it('마이크로초까지 있는 시각과 밀리초 아래만 다른 구간을 읽는다', () => {
    const report = parseContributionMarginReport({
      ...marginReport(),
      generatedAt: '2026-12-01T01:30:00.123456Z',
      from: '2026-11-01T00:00:00.000001Z',
      to: '2026-11-01T00:00:00.000002Z',
    });
    expect(report?.generatedAt).toBe('2026-12-01T01:30:00.123456Z');
    expect(report?.to).toBe('2026-11-01T00:00:00.000002Z');
  });

  it('확정 상태에 사유가 함께 와도 서버 사유를 그대로 둔다', () => {
    const report = parseContributionMarginReport(
      single('KRW', evidence('KRW', amounts, COMPLETE, [GOODS_COST_MISSING])),
    );
    expect(report?.currencies[0]?.totals.status.code).toBe('COMPLETE');
    expect(report?.currencies[0]?.totals.reasons.map(({ name }) => name)).toEqual([
      '상품 원가 누락',
    ]);
  });

  it('합성 픽스처는 산식과 순위 합계 한도를 지킨다', () => {
    const report = parseContributionMarginReport(marginReport());
    for (const section of report?.currencies ?? []) {
      const rows = [section.totals, ...section.salesRanking.map(({ totals }) => totals)];
      for (const row of rows) {
        if (row.contributionMargin === null) continue;
        expect(row.contributionMargin.amount).toBe(
          row.merchandiseNetSales.amount -
            row.knownGoodsCost.amount -
            row.knownPackagingCost.amount -
            row.knownNetPaymentFee.amount,
        );
      }
      const sum = (key: 'merchandiseNetSales' | 'knownGoodsCost' | 'knownPackagingCost') =>
        section.salesRanking.reduce((total, { totals }) => total + totals[key].amount, 0);
      expect(sum('merchandiseNetSales')).toBeLessThanOrEqual(
        section.totals.merchandiseNetSales.amount,
      );
      expect(sum('knownGoodsCost')).toBeLessThanOrEqual(section.totals.knownGoodsCost.amount);
      expect(sum('knownPackagingCost')).toBeLessThanOrEqual(
        section.totals.knownPackagingCost.amount,
      );
    }
    expect(report?.currencies[0]?.totals.reasons).toEqual([FEE_PROVISIONAL]);
  });

  it.each([
    ['알 수 없는 상태 코드', single('KRW', evidence('KRW', amounts, { ...COMPLETE, code: 'NEW' }))],
    ['미완성인데 공헌이익이 있음', single('KRW', evidence('KRW', amounts, INCOMPLETE))],
    [
      '확정인데 공헌이익이 없음',
      single('KRW', evidence('KRW', { ...amounts, margin: null }, COMPLETE)),
    ],
    [
      '섹션과 다른 통화의 금액',
      single('KRW', {
        ...evidence('KRW', amounts),
        knownGoodsCost: { amount: 1, currency: 'USD' },
      }),
    ],
    ['요청 통화와 다른 섹션', { ...single('KRW', evidence('KRW', amounts)), currency: 'USD' }],
    [
      '같은 통화 섹션이 둘',
      {
        ...marginReport(),
        currencies: [marginReport().currencies[0], marginReport().currencies[0]],
      },
    ],
    [
      '정수가 아닌 금액',
      single('KRW', {
        ...evidence('KRW', amounts),
        knownPackagingCost: { amount: 1.5, currency: 'KRW' },
      }),
    ],
    ['사유 모양이 다름', single('KRW', { ...evidence('KRW', amounts), reasons: ['SKU_MISSING'] })],
    ['리포트 ID 가 숫자', { ...marginReport(), reportId: 7 }],
    [
      '기간이 거꾸로',
      { ...marginReport(), from: '2026-12-01T00:00:00Z', to: '2026-11-01T00:00:00Z' },
    ],
    ['알 수 없는 요청 통화', { ...marginReport(), currency: 'EUR' }],
    ['정의 버전이 문자', { ...marginReport(), definitionVersion: 'v1' }],
    ['안내가 문자 목록이 아님', { ...marginReport(), notices: null }],
    [
      '순위 상품 ID 가 잘못됨',
      {
        ...marginReport(),
        currencies: [
          {
            ...marginReport().currencies[0],
            salesRanking: [{ rank: 1, productId: 'p-1', totals: evidence('KRW', amounts) }],
          },
        ],
      },
    ],
    ['본문이 없음', null],
  ])('계약과 다른 모양은 거절한다 — %s', (_, value) => {
    expect(parseContributionMarginReport(value)).toBeNull();
  });
});

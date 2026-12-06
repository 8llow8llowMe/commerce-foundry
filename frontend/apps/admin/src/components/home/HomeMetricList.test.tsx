import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import {
  TODAY_BASIS,
  VISIT_BASIS,
  WEEKLY_VISIT_BASIS,
  WEEKLY_ORDER_BASIS,
  type HomeMetric,
} from '@/lib/home/metrics';
import { HomeMetricList } from './HomeMetricList';

vi.mock('@/components/product/RefreshButton', () => ({
  RefreshButton: ({ children }: { children: string }) => <button type="button">{children}</button>,
}));

const REPORT_ID = '4611686018427387910';
const report = {
  reportId: REPORT_ID,
  startDate: '2026-12-01',
  endDate: '2026-12-01',
  generatedAt: '2026-12-01T16:05:00Z',
};

const orders: HomeMetric = {
  id: 'todayOrders',
  label: '오늘 주문',
  basis: TODAY_BASIS,
  href: '/orders?from=2026-12-02&to=2026-12-02',
  linkLabel: '오늘 주문 목록 보기',
  state: { kind: 'orders', count: 0 },
};
const visits: HomeMetric = {
  id: 'visits',
  label: '오늘 방문(유입)',
  basis: VISIT_BASIS,
  href: '/analytics?from=2026-12-02&to=2026-12-02',
  linkLabel: '방문 분석 보기',
  state: { kind: 'visits', visits: 1_340, pageViews: 5_200 },
};
const weeklyVisits: HomeMetric = {
  ...visits,
  id: 'weeklyVisits',
  label: '이번 주 방문(유입)',
  basis: WEEKLY_VISIT_BASIS,
  href: '/analytics?from=2026-11-30&to=2026-12-02',
  state: { kind: 'visits', visits: 0, pageViews: 5 },
};
const daily: HomeMetric = {
  id: 'dailySales',
  label: '어제 매출',
  basis: '저장된 일간 리포트의 순매출',
  href: `/reports/sales/${REPORT_ID}`,
  linkLabel: '리포트 상세 보기',
  state: {
    kind: 'sales',
    report,
    amounts: [
      { amount: 1_234_000, currency: 'KRW' },
      { amount: 8_950, currency: 'USD' },
    ],
  },
};
const weekly: HomeMetric = {
  id: 'weeklySales',
  label: '지난주 매출',
  basis: '저장된 주간 리포트의 순매출',
  href: '/reports/sales?periodType=WEEKLY',
  linkLabel: '매출 리포트 목록 보기',
  state: { kind: 'noReport' },
};

describe('HomeMetricList', () => {
  it('한 패널의 정의 목록에 숫자 · 기준 · 처리 화면 링크를 보이고 실제 0 은 숫자로 둔다', () => {
    const html = renderToStaticMarkup(<HomeMetricList metrics={[orders, visits, daily, weekly]} />);
    expect(html.match(/<dl /g)).toHaveLength(1);
    expect(html.match(/<dt /g)).toHaveLength(4);
    expect(html).toContain('>0건<');
    expect(html).toContain(TODAY_BASIS);
    expect(html).toContain('href="/orders?from=2026-12-02&amp;to=2026-12-02"');
    expect(html).toContain('>1,340회<');
    expect(html).toContain('페이지 조회는 5,200회입니다.');
    expect(html).toContain('href="/analytics?from=2026-12-02&amp;to=2026-12-02"');
    expect(html).toContain('1,234,000원');
    expect(html).toContain('$89.50');
    expect(html).toContain('저장된 일간 리포트의 순매출 · 2026-12-01 · 2026. 12. 2.');
    expect(html).toContain(`href="/reports/sales/${REPORT_ID}"`);
    expect(html).toContain('aria-label="어제 매출 리포트 상세 보기"');
    expect(html).toContain('저장된 주간 리포트가 없습니다.');
    expect(html).toContain('href="/reports/sales?periodType=WEEKLY"');
    expect(html).not.toContain('다시 불러오기');
    expect(html).not.toContain('다시 로그인');
  });

  it('이번 주 주문을 실제 0건과 같은 날짜의 주문 목록 링크로 표시한다', () => {
    const weeklyOrders: HomeMetric = {
      ...orders,
      id: 'weeklyOrders',
      label: '이번 주 주문',
      basis: WEEKLY_ORDER_BASIS,
      href: '/orders?from=2026-11-30&to=2026-12-02',
      linkLabel: '목록 보기',
    };
    const html = renderToStaticMarkup(<HomeMetricList metrics={[weeklyOrders]} />);
    expect(html).toContain('>이번 주 주문<');
    expect(html).toContain('>0건<');
    expect(html).toContain(WEEKLY_ORDER_BASIS);
    expect(html).toContain('aria-label="이번 주 주문 목록 보기"');
    expect(html).toContain('href="/orders?from=2026-11-30&amp;to=2026-12-02"');
  });

  it('주간 유입의 실제 0회와 페이지 조회를 표시하고 같은 기간 링크로 보낸다', () => {
    const html = renderToStaticMarkup(<HomeMetricList metrics={[visits, weeklyVisits]} />);
    expect(html).toContain('이번 주 방문(유입)');
    expect(html).toContain('>0회<');
    expect(html).toContain(WEEKLY_VISIT_BASIS);
    expect(html).toContain('페이지 조회는 5회입니다.');
    expect(html).toContain('aria-label="이번 주 방문(유입) 방문 분석 보기"');
    expect(html).toContain('href="/analytics?from=2026-11-30&amp;to=2026-12-02"');
  });

  it.each([
    ['noVisits', '이 기간에 기록된 페이지 조회가 없습니다. 수집 상태는 확인할 수 없습니다.'],
    ['error', '불러오지 못했습니다. 아래 버튼으로 다시 불러와 주세요.'],
  ] as const)('주간 상태 %s에 숫자 없이 안내와 분석 링크를 표시한다', (kind, message) => {
    const html = renderToStaticMarkup(
      <HomeMetricList metrics={[{ ...weeklyVisits, state: { kind } }]} />,
    );
    expect(html).toContain(message);
    expect(html).not.toContain('>0회<');
    expect(html).toContain('href="/analytics?from=2026-11-30&amp;to=2026-12-02"');
  });

  it('권한 없음 · 로그인 만료는 숫자 대신 문장으로 두고 링크를 숨기며 다시 로그인 링크를 둔다', () => {
    const html = renderToStaticMarkup(
      <HomeMetricList
        metrics={[
          { ...orders, href: null, state: { kind: 'unauthorized' } },
          { ...visits, href: null, state: { kind: 'forbidden' } },
        ]}
      />,
    );
    expect(html).toContain('로그인이 만료되었습니다. 다시 로그인해 주세요.');
    expect(html).toContain('조회 권한이 없습니다.');
    expect(html).not.toContain('0건');
    expect(html).not.toContain(TODAY_BASIS);
    expect(html).not.toContain('href="/orders');
    expect(html).not.toContain('href="/analytics');
    expect(html).toContain('href="/login"');
    expect(html).not.toContain('다시 불러오기');
  });

  it('조회 실패는 0 과 섞지 않고 다시 불러오기를 두며, 나머지 지표는 그대로 보인다', () => {
    const html = renderToStaticMarkup(
      <HomeMetricList metrics={[{ ...orders, state: { kind: 'error' } }, visits]} />,
    );
    expect(html).toContain('불러오지 못했습니다. 아래 버튼으로 다시 불러와 주세요.');
    expect(html).not.toContain('0건');
    expect(html).toContain('>1,340회<');
    expect(html).toContain('>핵심 지표 다시 불러오기</button>');
  });

  it('방문 집계 없음 · 리포트 형식 불명 · 통화 없는 리포트를 각각 문장으로 보인다', () => {
    const html = renderToStaticMarkup(
      <HomeMetricList
        metrics={[
          { ...visits, state: { kind: 'noVisits' } },
          { ...daily, state: { kind: 'unreadableReport', report } },
          { ...weekly, state: { kind: 'sales', report, amounts: [] } },
        ]}
      />,
    );
    expect(html).toContain('이 기간에 기록된 페이지 조회가 없습니다.');
    expect(html).not.toContain('0회');
    expect(html).toContain('리포트 내용을 이 화면에서 읽을 수 없습니다.');
    expect(html).toContain(`href="/reports/sales/${REPORT_ID}"`);
    expect(html).toContain('이 기간 리포트에 기록된 매출이 없습니다.');
    expect(html).not.toContain('0원');
  });
});

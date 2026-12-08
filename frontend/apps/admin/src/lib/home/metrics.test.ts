import { ApiError } from '@cf/api-client';
import { describe, expect, it, vi } from 'vitest';
import {
  SALES_REPORT_ID,
  SALES_REPORT_META,
  salesReportResult,
} from '@/lib/sales-report/test-fixtures';
import { startHomeMetrics, type HomeMetric } from './metrics';
import type { HomeLoad } from './request';

// 2026-12-02 12:00 KST
const NOW = new Date('2026-12-02T03:00:00Z');
const ORDERS =
  '/api/v1/admin/orders?from=2026-12-01T15%3A00%3A00Z&to=2026-12-02T15%3A00%3A00Z&page=0&size=1';
const WEEKLY_ORDERS =
  '/api/v1/admin/orders?from=2026-11-29T15%3A00%3A00Z&to=2026-12-02T15%3A00%3A00Z&page=0&size=1';
const VISITS = '/api/v1/admin/analytics/summary?from=2026-12-02&to=2026-12-02';
const WEEKLY_VISITS = '/api/v1/admin/analytics/summary?from=2026-11-30&to=2026-12-02';
const DAILY_LIST = '/api/v1/admin/reports/sales?periodType=DAILY&page=0&size=10';
const WEEKLY_LIST = '/api/v1/admin/reports/sales?periodType=WEEKLY&page=0&size=10';
const DAILY_ID = '4611686018427387910';
const DAILY_DETAIL = `/api/v1/admin/reports/sales/${DAILY_ID}`;
const WEEKLY_DETAIL = `/api/v1/admin/reports/sales/${SALES_REPORT_ID}`;

const summary = (pageViews: number, visits: number) => ({
  pageViews,
  visits,
  averageDwellSeconds: null,
  pages: [],
});

const dailyMeta = {
  ...SALES_REPORT_META,
  reportId: DAILY_ID,
  periodType: { code: 'DAILY', name: '일간', description: '' },
  startDate: '2026-12-01',
  endDate: '2026-12-01',
  generatedAt: '2026-12-01T16:05:00Z',
};

const reportCurrencies = () => {
  const [krw, usd] = salesReportResult().currencies;
  return [
    krw!,
    {
      ...usd!,
      shippingScopes: [
        {
          shippingScope: 'INTERNATIONAL',
          orderCount: 2,
          grossAmount: 100,
          refundedAmount: 225,
          netAmount: -125,
        },
      ],
    },
  ] as const;
};

const dailyResult = () => ({
  ...salesReportResult(),
  periodType: 'DAILY',
  startDate: '2026-12-01',
  endDate: '2026-12-01',
  previousStartDate: '2026-11-30',
  previousEndDate: '2026-11-30',
  missingDates: [],
  currencies: reportCurrencies(),
});
const weeklyMeta = {
  ...SALES_REPORT_META,
  startDate: '2026-11-23',
  endDate: '2026-11-29',
  generatedAt: '2026-11-29T22:30:00Z',
};
const weeklyResult = () => ({
  ...salesReportResult(),
  startDate: weeklyMeta.startDate,
  endDate: weeklyMeta.endDate,
  previousStartDate: '2026-11-16',
  previousEndDate: '2026-11-22',
  missingDates: ['2026-11-25'],
  currencies: reportCurrencies(),
});
const listOf = (...contents: unknown[]) => ({
  contents,
  page: 0,
  size: 1,
  totalElements: contents.length,
  totalPages: contents.length,
});

type Routes = Record<string, unknown>;

function loader(routes: Routes) {
  return vi.fn<HomeLoad>(async (path) => {
    if (!(path in routes)) throw new Error(`unexpected ${path}`);
    const value = routes[path];
    if (value instanceof Error) throw value;
    return value;
  });
}

const okRoutes = (): Routes => ({
  [ORDERS]: { totalElements: 12, contents: [{ orderName: '목록 내용' }] },
  [WEEKLY_ORDERS]: { totalElements: 62, contents: [{ orderName: '주간 목록 내용' }] },
  [VISITS]: summary(1_200, 340),
  [WEEKLY_VISITS]: summary(3_600, 920),
  [DAILY_LIST]: listOf(dailyMeta),
  [DAILY_DETAIL]: { ...dailyMeta, notices: [], result: dailyResult() },
  [WEEKLY_LIST]: listOf(weeklyMeta),
  [WEEKLY_DETAIL]: { ...weeklyMeta, notices: [], result: weeklyResult() },
});

const byId = (metrics: HomeMetric[], id: HomeMetric['id']) =>
  metrics.find((metric) => metric.id === id)!;

function loadHomeMetrics(...args: Parameters<typeof startHomeMetrics>) {
  return Promise.all(startHomeMetrics(...args).map(({ result }) => result));
}

describe('startHomeMetrics', () => {
  it('주간 주문 응답이 보류되어도 정상값·빈 결과·거부 상태가 개별적으로 도착한다', async () => {
    let releaseOrders!: (value: unknown) => void;
    const held = new Promise<unknown>((resolve) => {
      releaseOrders = resolve;
    });
    const load = loader({
      ...okRoutes(),
      [WEEKLY_ORDERS]: held,
      [VISITS]: summary(0, 0),
      [WEEKLY_VISITS]: new ApiError('forbidden', 403, null, null),
      [WEEKLY_LIST]: listOf(),
    });
    const requests = startHomeMetrics('OWNER', load, NOW);
    const request = (id: HomeMetric['id']) => requests.find((item) => item.id === id)!.result;
    const weeklyCompleted = vi.fn();
    void request('weeklyOrders').then(weeklyCompleted);
    try {
      await expect(request('todayOrders')).resolves.toMatchObject({
        state: { kind: 'orders', count: 12 },
      });
      await expect(request('visits')).resolves.toMatchObject({ state: { kind: 'noVisits' } });
      await expect(request('weeklyVisits')).resolves.toMatchObject({
        state: { kind: 'forbidden' },
        href: null,
      });
      await expect(request('weeklySales')).resolves.toMatchObject({ state: { kind: 'noReport' } });
      expect(weeklyCompleted).not.toHaveBeenCalled();
    } finally {
      releaseOrders({ totalElements: 0 });
    }
    await expect(request('weeklyOrders')).resolves.toMatchObject({
      state: { kind: 'orders', count: 0 },
    });
  });
  it('오늘과 이번 주의 주문 · 방문(KST)과 최근 저장 리포트의 통화별 순매출을 캐시 없이 병렬로 읽는다', async () => {
    const load = loader(okRoutes());
    const metrics = await loadHomeMetrics('OWNER', load, NOW);

    const options = expect.objectContaining({ cache: 'no-store', signal: expect.any(AbortSignal) });
    expect(load.mock.calls.map(([path]) => path).sort()).toEqual(
      [
        ORDERS,
        WEEKLY_ORDERS,
        VISITS,
        WEEKLY_VISITS,
        DAILY_LIST,
        DAILY_DETAIL,
        WEEKLY_LIST,
        WEEKLY_DETAIL,
      ].sort(),
    );
    for (const [, init] of load.mock.calls) expect(init).toEqual(options);

    expect(metrics.map(({ id }) => id)).toEqual([
      'todayOrders',
      'weeklyOrders',
      'visits',
      'weeklyVisits',
      'dailySales',
      'weeklySales',
    ]);
    expect(byId(metrics, 'todayOrders')).toMatchObject({
      href: '/orders?from=2026-12-02&to=2026-12-02',
      state: { kind: 'orders', count: 12 },
    });
    expect(byId(metrics, 'weeklyOrders')).toMatchObject({
      label: '이번 주 주문',
      href: '/orders?from=2026-11-30&to=2026-12-02',
      state: { kind: 'orders', count: 62 },
    });
    expect(byId(metrics, 'visits')).toMatchObject({
      href: '/analytics?from=2026-12-02&to=2026-12-02',
      state: { kind: 'visits', visits: 340, pageViews: 1_200 },
    });
    expect(byId(metrics, 'weeklyVisits')).toMatchObject({
      label: '이번 주 방문(유입)',
      href: '/analytics?from=2026-11-30&to=2026-12-02',
      state: { kind: 'visits', visits: 920, pageViews: 3_600 },
    });
    expect(byId(metrics, 'dailySales')).toEqual({
      id: 'dailySales',
      label: '어제 매출',
      basis: '저장된 일간 리포트의 순매출',
      currentPeriod: { from: '2026-12-02', to: '2026-12-02' },
      href: `/reports/sales/${DAILY_ID}`,
      linkLabel: '리포트 상세 보기',
      state: {
        kind: 'sales',
        report: {
          reportId: DAILY_ID,
          startDate: '2026-12-01',
          endDate: '2026-12-01',
          generatedAt: '2026-12-01T16:05:00Z',
          zone: 'Asia/Seoul',
        },
        currencies: [
          { amount: 9000, currency: 'KRW', lastRecordedDate: '2026-12-01', missingDates: [] },
          { amount: -125, currency: 'USD', lastRecordedDate: '2026-12-01', missingDates: [] },
        ],
        missingDates: [],
      },
    });
    expect(byId(metrics, 'weeklySales')).toMatchObject({
      label: '지난주 매출',
      currentPeriod: { from: '2026-11-30', to: '2026-12-02' },
      href: `/reports/sales/${SALES_REPORT_ID}`,
      state: {
        kind: 'sales',
        missingDates: ['2026-11-25'],
        currencies: [
          { amount: 9000, currency: 'KRW', lastRecordedDate: null, missingDates: null },
          { amount: -125, currency: 'USD', lastRecordedDate: null, missingDates: null },
        ],
      },
    });
    expect(JSON.stringify(metrics)).not.toContain('목록 내용');
  });

  it.each([
    {
      now: '2026-12-01T14:59:59Z',
      today: '2026-12-01',
      from: '2026-11-30T15',
      to: '2026-12-01T15',
    },
    {
      now: '2026-12-01T15:00:00Z',
      today: '2026-12-02',
      from: '2026-12-01T15',
      to: '2026-12-02T15',
    },
  ])(
    '오늘은 서버 시각의 한국 날짜다 — UTC 15시가 날짜 경계 ($now)',
    async ({ now, today, from, to }) => {
      const load = vi.fn<HomeLoad>(async () => ({ totalElements: 0 }));
      const metrics = await loadHomeMetrics('STAFF', load, new Date(now));
      const [path] = load.mock.calls[0]!;
      const params = new URLSearchParams(path.split('?')[1]);
      expect(params.get('from')).toBe(`${from}:00:00Z`);
      expect(params.get('to')).toBe(`${to}:00:00Z`);
      expect(params.get('status')).toBeNull();
      expect(params.get('size')).toBe('1');

      expect(byId(metrics, 'todayOrders').href).toBe(`/orders?from=${today}&to=${today}`);
    },
  );

  it.each([
    ['2026-12-06T14:59:59Z', '2026-11-30', '2026-12-06', 2, '지난주 매출'],
    ['2026-12-06T15:00:00Z', '2026-12-07', '2026-12-07', 1, '최근 주간 매출'],
    ['2027-01-01T03:00:00Z', '2026-12-28', '2027-01-01', 2, '최근 주간 매출'],
  ])(
    '이번 주는 한국 날짜의 월요일부터 오늘까지다 (%s)',
    async (now, from, to, callCount, weeklyLabel) => {
      const routes = okRoutes();
      const load = vi.fn<HomeLoad>(async (path) => {
        if (path.startsWith('/api/v1/admin/analytics/')) return summary(10, 2);
        if (path.startsWith('/api/v1/admin/reports/')) return routes[path];
        return { totalElements: 0 };
      });
      const metrics = await loadHomeMetrics('ADMIN', load, new Date(now));
      const todayPath = `/api/v1/admin/analytics/summary?from=${to}&to=${to}`;
      const weekPath = `/api/v1/admin/analytics/summary?from=${from}&to=${to}`;
      const calls = load.mock.calls
        .map(([path]) => path)
        .filter((path) => path.includes('/analytics/'));
      expect(calls).toEqual(callCount === 1 ? [todayPath] : [todayPath, weekPath]);
      expect(byId(metrics, 'weeklyVisits')).toMatchObject({
        href: `/analytics?from=${from}&to=${to}`,
        state: { kind: 'visits', visits: 2, pageViews: 10 },
      });
      expect(byId(metrics, 'visits').state).toEqual({ kind: 'visits', visits: 2, pageViews: 10 });
      expect(byId(metrics, 'dailySales')).toMatchObject({ currentPeriod: { from: to, to } });
      expect(byId(metrics, 'weeklySales')).toMatchObject({
        label: weeklyLabel,
        currentPeriod: { from, to },
        state: { report: { startDate: '2026-11-23', endDate: '2026-11-29' } },
      });
    },
  );

  it.each([
    ['2026-12-06T14:59:59Z', '2026-11-30', '2026-12-06', '2026-11-29', '2026-12-06', 2],
    ['2026-12-06T15:00:00Z', '2026-12-07', '2026-12-07', '2026-12-06', '2026-12-07', 1],
    ['2027-01-01T03:00:00Z', '2026-12-28', '2027-01-01', '2026-12-27', '2027-01-01', 2],
  ])(
    '주간 주문의 한국 날짜와 서버의 UTC 경계가 일치한다 (%s)',
    async (now, from, to, utcFrom, utcTo, callCount) => {
      const load = vi.fn<HomeLoad>().mockResolvedValueOnce({ totalElements: 3 });
      load.mockResolvedValue({ totalElements: 7 });
      const metrics = await loadHomeMetrics('STAFF', load, new Date(now));
      expect(load).toHaveBeenCalledTimes(callCount);
      const [path] = load.mock.calls.at(-1)!;
      const url = new URL(path, 'https://admin.example.test');
      expect(url.pathname).toBe('/api/v1/admin/orders');
      expect(Object.fromEntries(url.searchParams)).toEqual({
        from: `${utcFrom}T15:00:00Z`,
        to: `${utcTo}T15:00:00Z`,
        page: '0',
        size: '1',
      });
      expect(byId(metrics, 'todayOrders').state).toEqual({ kind: 'orders', count: 3 });
      expect(byId(metrics, 'weeklyOrders')).toMatchObject({
        href: `/orders?from=${from}&to=${to}`,
        state: { kind: 'orders', count: callCount === 1 ? 3 : 7 },
      });
    },
  );

  it.each([
    { response: { totalElements: 0 }, state: { kind: 'orders', count: 0 }, link: true },
    { response: { totalElements: '0' }, state: { kind: 'error' }, link: true },
    {
      response: new DOMException('timed out', 'TimeoutError'),
      state: { kind: 'error' },
      link: true,
    },
    {
      response: new ApiError('forbidden', 403, null, null),
      state: { kind: 'forbidden' },
      link: false,
    },
    {
      response: new ApiError('unauthorized', 401, null, null),
      state: { kind: 'unauthorized' },
      link: false,
    },
  ])(
    '주간 주문 상태 $state.kind를 오늘 주문과 독립적으로 표시한다',
    async ({ response, state, link }) => {
      const metrics = await loadHomeMetrics(
        'OWNER',
        loader({ ...okRoutes(), [WEEKLY_ORDERS]: response }),
        NOW,
      );
      expect(byId(metrics, 'todayOrders').state).toEqual({ kind: 'orders', count: 12 });
      expect(byId(metrics, 'weeklyOrders')).toMatchObject({
        state,
        href: link ? '/orders?from=2026-11-30&to=2026-12-02' : null,
      });
    },
  );

  it.each([
    { response: null, state: { kind: 'error' } },
    { response: summary(0, 9), state: { kind: 'error' } },
    { response: new DOMException('timed out', 'TimeoutError'), state: { kind: 'error' } },
    { response: summary(0, 0), state: { kind: 'noVisits' } },
    { response: summary(5, 0), state: { kind: 'visits', visits: 0, pageViews: 5 } },
  ])(
    '주간 조회의 빈 값·오류·실제 0회를 구분하고 오늘 방문을 유지한다 ($state.kind)',
    async ({ response, state }) => {
      const metrics = await loadHomeMetrics(
        'OWNER',
        loader({ ...okRoutes(), [WEEKLY_VISITS]: response }),
        NOW,
      );
      expect(byId(metrics, 'weeklyVisits')).toMatchObject({
        href: '/analytics?from=2026-11-30&to=2026-12-02',
        state,
      });
      expect(byId(metrics, 'visits').state).toEqual({
        kind: 'visits',
        visits: 340,
        pageViews: 1_200,
      });
    },
  );

  it('주간 응답의 접근 거절은 링크를 숨기고 오늘 응답을 유지한다', async () => {
    const metrics = await loadHomeMetrics(
      'OWNER',
      loader({
        ...okRoutes(),
        [WEEKLY_VISITS]: new ApiError('forbidden', 403, null, null),
      }),
      NOW,
    );
    expect(byId(metrics, 'weeklyVisits')).toMatchObject({
      href: null,
      state: { kind: 'forbidden' },
    });
    expect(byId(metrics, 'visits').state.kind).toBe('visits');
  });

  it('권한이 없는 지표는 부르지 않고 링크 없이 권한 없음으로 둔다', async () => {
    const staff = loader(okRoutes());
    const staffMetrics = await loadHomeMetrics('STAFF', staff, NOW);
    expect(staff.mock.calls.map(([path]) => path)).toEqual([ORDERS, WEEKLY_ORDERS]);
    for (const id of ['visits', 'weeklyVisits', 'dailySales', 'weeklySales'] as const) {
      expect(byId(staffMetrics, id)).toMatchObject({ href: null, state: { kind: 'forbidden' } });
    }

    // MANAGER 는 REPORT_READ 가 있지만 방문 분석은 ADMIN · OWNER 만이다
    const manager = loader(okRoutes());
    const managerMetrics = await loadHomeMetrics('MANAGER', manager, NOW);
    expect(manager.mock.calls.some(([path]) => path.startsWith('/api/v1/admin/analytics/'))).toBe(
      false,
    );
    expect(byId(managerMetrics, 'visits').state).toEqual({ kind: 'forbidden' });
    expect(byId(managerMetrics, 'weeklyVisits')).toMatchObject({
      href: null,
      state: { kind: 'forbidden' },
    });
    expect(byId(managerMetrics, 'dailySales').state.kind).toBe('sales');
  });

  it('역할을 모르면 모두 부르고 401 · 403 · 그 밖의 실패를 지표마다 나눈다', async () => {
    const load = loader({
      ...okRoutes(),
      [ORDERS]: new ApiError('unauthorized', 401, null, null),
      [VISITS]: new ApiError('forbidden', 403, null, null),
      [DAILY_LIST]: new DOMException('timed out', 'TimeoutError'),
      [WEEKLY_DETAIL]: new ApiError('notFound', 404, null, null),
    });
    const metrics = await loadHomeMetrics(null, load, NOW);
    expect(byId(metrics, 'todayOrders')).toMatchObject({
      href: null,
      state: { kind: 'unauthorized' },
    });
    expect(byId(metrics, 'visits')).toMatchObject({ href: null, state: { kind: 'forbidden' } });
    expect(byId(metrics, 'dailySales')).toMatchObject({
      label: '최근 일간 매출',
      href: '/reports/sales?periodType=DAILY',
      state: { kind: 'error' },
    });
    expect(byId(metrics, 'weeklySales').state).toEqual({ kind: 'error' });
  });

  it.each([null, {}, { totalElements: '3' }, { totalElements: -1 }, { totalElements: 1.5 }])(
    '주문 건수를 읽을 수 없으면 0 이 아니라 오류다 (%o)',
    async (response) => {
      const metrics = await loadHomeMetrics(
        'OWNER',
        loader({ ...okRoutes(), [ORDERS]: response }),
        NOW,
      );
      expect(byId(metrics, 'todayOrders').state).toEqual({ kind: 'error' });
    },
  );

  it('방문 요약이 모양과 다르면 오류, 화면 조회가 하나도 없으면 집계 없음, 유입 0 은 숫자 0 이다', async () => {
    const cases = [
      {
        response: { pageViews: '1', visits: 0, averageDwellSeconds: null, pages: [] },
        kind: 'error',
      },
      { response: summary(0, 0), kind: 'noVisits' },
    ];
    for (const { response, kind } of cases) {
      const metrics = await loadHomeMetrics(
        'OWNER',
        loader({ ...okRoutes(), [VISITS]: response }),
        NOW,
      );
      expect(byId(metrics, 'visits').state).toEqual({ kind });
    }
    const metrics = await loadHomeMetrics(
      'OWNER',
      loader({ ...okRoutes(), [VISITS]: summary(5, 0) }),
      NOW,
    );
    expect(byId(metrics, 'visits').state).toEqual({ kind: 'visits', visits: 0, pageViews: 5 });
  });

  it('저장된 리포트가 없으면 상세를 부르지 않고 리포트 목록으로 보낸다', async () => {
    const load = loader({ ...okRoutes(), [DAILY_LIST]: listOf(), [WEEKLY_LIST]: listOf() });
    const metrics = await loadHomeMetrics('OWNER', load, NOW);
    expect(load.mock.calls.map(([path]) => path)).not.toContain(DAILY_DETAIL);
    expect(byId(metrics, 'dailySales')).toMatchObject({
      label: '최근 일간 매출',
      href: '/reports/sales?periodType=DAILY',
      linkLabel: '매출 리포트 목록 보기',
      state: { kind: 'noReport' },
    });
    expect(byId(metrics, 'weeklySales')).toMatchObject({
      label: '최근 주간 매출',
      href: '/reports/sales?periodType=WEEKLY',
      state: { kind: 'noReport' },
    });
  });

  it('리포트 목록 · 상세 모양이 틀리면 오류, 결과만 읽을 수 없으면 상세 링크를 둔다', async () => {
    const broken = await loadHomeMetrics(
      'OWNER',
      loader({
        ...okRoutes(),
        [DAILY_LIST]: {
          contents: [{ reportId: 'x' }],
          page: 0,
          size: 1,
          totalElements: 1,
          totalPages: 1,
        },
        [WEEKLY_DETAIL]: { ...weeklyMeta, reportId: DAILY_ID, notices: [], result: weeklyResult() },
      }),
      NOW,
    );
    expect(byId(broken, 'dailySales').state).toEqual({ kind: 'error' });
    expect(byId(broken, 'weeklySales').state).toEqual({ kind: 'error' });

    const unreadable = await loadHomeMetrics(
      'OWNER',
      loader({
        ...okRoutes(),
        [DAILY_DETAIL]: { ...dailyMeta, definitionVersion: 'v2', notices: [], result: {} },
      }),
      NOW,
    );
    expect(byId(unreadable, 'dailySales')).toMatchObject({
      label: '최근 일간 매출',
      href: `/reports/sales/${DAILY_ID}`,
      state: {
        kind: 'unreadableReport',
        report: {
          reportId: DAILY_ID,
          startDate: '2026-12-01',
          endDate: '2026-12-01',
          zone: null,
        },
      },
    });
  });

  it.each([
    { periodType: { code: 'DAILY', name: '일간', description: '' } },
    { startDate: '2026-11-24' },
    { endDate: '2026-11-28' },
  ])('목록과 상세의 주기나 기간이 다르면 목록 링크와 오류를 표시한다 (%o)', async (difference) => {
    const metrics = await loadHomeMetrics(
      'OWNER',
      loader({
        ...okRoutes(),
        [WEEKLY_DETAIL]: { ...weeklyMeta, ...difference, notices: [], result: weeklyResult() },
      }),
      NOW,
    );
    expect(byId(metrics, 'weeklySales')).toMatchObject({
      href: '/reports/sales?periodType=WEEKLY',
      state: { kind: 'error' },
    });
  });

  it('리포트 목록의 401과 상세의 403은 각각 지표에 표시하고 링크를 숨긴다', async () => {
    const load = loader({
      ...okRoutes(),
      [DAILY_LIST]: new ApiError('unauthorized', 401, null, null),
      [WEEKLY_DETAIL]: new ApiError('forbidden', 403, null, null),
    });
    const metrics = await loadHomeMetrics('OWNER', load, NOW);
    expect(byId(metrics, 'dailySales')).toMatchObject({
      href: null,
      state: { kind: 'unauthorized' },
    });
    expect(byId(metrics, 'weeklySales')).toMatchObject({
      href: null,
      state: { kind: 'forbidden' },
    });
    expect(load.mock.calls.map(([path]) => path)).not.toContain(DAILY_DETAIL);
  });

  it.each(['v1', 'v2'])(
    '%s에서 읽을 일별 배열이 없으면 현재 기간의 배송 범위 합계로 금액을 확인한다',
    async (definitionVersion) => {
      const [krw, usd] = reportCurrencies();
      const meta = { ...dailyMeta, definitionVersion };
      const daily = {
        ...dailyResult(),
        currencies: [
          { ...krw, dailyNetSales: [{ date: '2026-11-30', netAmount: 9000 }] },
          {
            ...usd,
            totals: { ...usd.totals, netAmount: 0 },
            shippingScopes: [],
            paymentMethods: [{ method: 'CARD', approvalCount: 1, grossApprovedAmount: 125 }],
          },
        ],
      };
      const empty = {
        ...weeklyResult(),
        currencies: [],
        missingDates: [
          '2026-11-23',
          '2026-11-24',
          '2026-11-25',
          '2026-11-26',
          '2026-11-27',
          '2026-11-28',
          '2026-11-29',
        ],
        sourceDefinitionVersions: [],
      };
      const metrics = await loadHomeMetrics(
        'OWNER',
        loader({
          ...okRoutes(),
          [DAILY_LIST]: listOf(meta),
          [DAILY_DETAIL]: { ...meta, notices: [], result: daily },
          [WEEKLY_DETAIL]: { ...weeklyMeta, notices: [], result: empty },
        }),
        NOW,
      );
      expect(byId(metrics, 'dailySales').state).toMatchObject({
        kind: 'sales',
        currencies: [
          {
            amount: 9000,
            currency: 'KRW',
            lastRecordedDate: definitionVersion === 'v1' ? '2026-12-01' : null,
          },
          { amount: null, currency: 'USD', lastRecordedDate: null, missingDates: null },
        ],
      });
      expect(byId(metrics, 'weeklySales')).toMatchObject({
        href: `/reports/sales/${SALES_REPORT_ID}`,
        state: { kind: 'sales', currencies: [], missingDates: empty.missingDates },
      });
    },
  );

  it('v2는 통화마다 마지막 기록과 기록 없는 날짜를 구분하고 저장 합계를 유지한다', async () => {
    const [krw, usd] = reportCurrencies();
    const meta = { ...weeklyMeta, definitionVersion: 'v2' };
    const result = {
      ...weeklyResult(),
      truncatedDates: ['2026-11-27'],
      currencies: [
        {
          ...krw,
          dailyNetSales: [
            { date: '2026-11-23', netAmount: 10000 },
            { date: '2026-11-26', netAmount: -1000 },
            { date: '2026-11-27', netAmount: 0 },
          ],
        },
        { ...usd, dailyNetSales: [{ date: '2026-11-26', netAmount: -125 }] },
      ],
    };
    const metrics = await loadHomeMetrics(
      'OWNER',
      loader({
        ...okRoutes(),
        [WEEKLY_LIST]: listOf(meta),
        [WEEKLY_DETAIL]: { ...meta, notices: [], result },
      }),
      NOW,
    );
    expect(byId(metrics, 'weeklySales').state).toMatchObject({
      kind: 'sales',
      missingDates: ['2026-11-25'],
      currencies: [
        {
          amount: 9000,
          currency: 'KRW',
          lastRecordedDate: '2026-11-27',
          missingDates: ['2026-11-24', '2026-11-25', '2026-11-28', '2026-11-29'],
        },
        {
          amount: -125,
          currency: 'USD',
          lastRecordedDate: '2026-11-26',
          missingDates: [
            '2026-11-23',
            '2026-11-24',
            '2026-11-25',
            '2026-11-27',
            '2026-11-28',
            '2026-11-29',
          ],
        },
      ],
    });
  });

  it('v2의 실제 순매출 0원은 기록이며 빈 추이의 0은 금액으로 표시하지 않는다', async () => {
    const [krw, usd] = reportCurrencies();
    const meta = { ...dailyMeta, definitionVersion: 'v2' };
    const result = {
      ...dailyResult(),
      currencies: [
        {
          ...krw,
          totals: { ...krw.totals, refundedAmount: krw.totals.grossAmount, netAmount: 0 },
          dailyNetSales: [{ date: '2026-12-01', netAmount: 0 }],
        },
        { ...usd, totals: { ...usd.totals, netAmount: 0 }, shippingScopes: [], dailyNetSales: [] },
      ],
    };
    const metrics = await loadHomeMetrics(
      'OWNER',
      loader({
        ...okRoutes(),
        [DAILY_LIST]: listOf(meta),
        [DAILY_DETAIL]: { ...meta, notices: [], result },
      }),
      NOW,
    );
    expect(byId(metrics, 'dailySales').state).toMatchObject({
      kind: 'sales',
      currencies: [
        { amount: 0, currency: 'KRW', lastRecordedDate: '2026-12-01', missingDates: [] },
        { amount: null, currency: 'USD', lastRecordedDate: null, missingDates: ['2026-12-01'] },
      ],
    });
  });

  it('가장 최근에 끝난 기간이 아닌 리포트는 "최근" 으로 부른다', async () => {
    const olderDaily = { ...dailyMeta, startDate: '2026-11-28', endDate: '2026-11-28' };
    const olderDailyResult = {
      ...dailyResult(),
      startDate: '2026-11-28',
      endDate: '2026-11-28',
      previousStartDate: '2026-11-27',
      previousEndDate: '2026-11-27',
    };
    const metrics = await loadHomeMetrics(
      'OWNER',
      loader({
        ...okRoutes(),
        [DAILY_LIST]: listOf(olderDaily),
        [DAILY_DETAIL]: { ...olderDaily, notices: [], result: olderDailyResult },
        [WEEKLY_LIST]: listOf(SALES_REPORT_META),
        [WEEKLY_DETAIL]: { ...SALES_REPORT_META, notices: [], result: salesReportResult() },
      }),
      NOW,
    );
    expect(byId(metrics, 'dailySales').label).toBe('최근 일간 매출');
    expect(byId(metrics, 'weeklySales').label).toBe('최근 주간 매출');
  });

  it('지난 기간을 다시 만들어 첫 줄이 되어도 끝 날짜가 가장 늦은 리포트를 읽고, 같으면 앞 줄이다', async () => {
    const regeneratedId = '4611686018427387920';
    const regenerated = {
      ...SALES_REPORT_META,
      reportId: regeneratedId,
      generatedAt: '2026-12-02T01:00:00Z',
    };
    const sameEndId = '4611686018427387921';
    const sameEndNewer = { ...dailyMeta, reportId: sameEndId };
    const load = loader({
      ...okRoutes(),
      [WEEKLY_LIST]: listOf(regenerated, weeklyMeta),
      [DAILY_LIST]: listOf(sameEndNewer, dailyMeta),
      [`/api/v1/admin/reports/sales/${sameEndId}`]: {
        ...sameEndNewer,
        notices: [],
        result: dailyResult(),
      },
    });
    const metrics = await loadHomeMetrics('OWNER', load, NOW);

    const paths = load.mock.calls.map(([path]) => path);
    expect(paths).toContain(WEEKLY_DETAIL);
    expect(paths).not.toContain(`/api/v1/admin/reports/sales/${regeneratedId}`);
    expect(paths).not.toContain(DAILY_DETAIL);
    expect(byId(metrics, 'weeklySales')).toMatchObject({
      label: '지난주 매출',
      state: { kind: 'sales', report: { reportId: SALES_REPORT_ID, endDate: '2026-11-29' } },
    });
    expect(byId(metrics, 'dailySales').state).toMatchObject({ report: { reportId: sameEndId } });
  });

  it.each([
    ['2026-11-23', '2026-11-29', 'Asia/Seoul', '지난주 매출'],
    ['2026-11-24', '2026-11-30', 'Asia/Seoul', '최근 주간 매출'],
    ['2026-11-25', '2026-12-01', 'Asia/Seoul', '최근 주간 매출'],
    ['2026-11-24', '2026-11-29', 'Asia/Seoul', '최근 주간 매출'],
    ['2026-11-23', '2026-11-29', 'America/Los_Angeles', '최근 주간 매출'],
  ])(
    '주간 라벨은 날짜 범위 %s~%s와 매장 시간대 %s를 확인한다',
    async (startDate, endDate, zone, label) => {
      const meta = { ...weeklyMeta, startDate, endDate };
      const metrics = await loadHomeMetrics(
        'OWNER',
        loader({
          ...okRoutes(),
          [WEEKLY_LIST]: listOf(meta),
          [WEEKLY_DETAIL]: {
            ...meta,
            notices: [],
            result: { ...weeklyResult(), startDate, endDate, zone },
          },
        }),
        NOW,
      );
      expect(byId(metrics, 'weeklySales')).toMatchObject({
        label,
        state: { report: { startDate, endDate, zone } },
      });
    },
  );

  it('일간의 시작일과 종료일이 모두 어제일 때 어제 매출로 부른다', async () => {
    const meta = { ...dailyMeta, startDate: '2026-11-30' };
    const result = {
      ...dailyResult(),
      startDate: meta.startDate,
      previousStartDate: '2026-11-29',
      previousEndDate: '2026-11-29',
    };
    const metrics = await loadHomeMetrics(
      'OWNER',
      loader({
        ...okRoutes(),
        [DAILY_LIST]: listOf(meta),
        [DAILY_DETAIL]: { ...meta, notices: [], result },
      }),
      NOW,
    );
    expect(byId(metrics, 'dailySales')).toMatchObject({
      label: '최근 일간 매출',
      state: { kind: 'sales', report: { startDate: '2026-11-30', endDate: '2026-12-01' } },
    });
  });
});

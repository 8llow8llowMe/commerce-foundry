import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { createServer } from 'node:http';
import { SALES_REPORT_META, salesReportResult } from '../../lib/sales-report/test-fixtures.ts';

export const LOOPBACK = '127.0.0.1';
export const VISIT_SUMMARY = '/api/v1/admin/analytics/summary';
export const VISIT_COUNTRIES = '/api/v1/admin/analytics/countries';
export const ORDERS = '/api/v1/admin/orders';
export const SALES_REPORTS = '/api/v1/admin/reports/sales';
export const SALES_REPORT_OBSERVATION = SALES_REPORTS + '/scheduled-observation';
export const SALES_REPORT_IDS = {
  daily: '4611686018427387910',
  weekly: '4611686018427387908',
  emptyDaily: '4611686018427387912',
  scheduledDaily: '4611686018427387913',
};

const baseSnapshot = salesReportResult();
const daily = {
  ...SALES_REPORT_META,
  reportId: SALES_REPORT_IDS.daily,
  periodType: { code: 'DAILY', name: '일간', description: '' },
  source: { code: 'REQUESTED', name: '요청 생성', description: '운영자가 요청해 만들었습니다.' },
  jobId: '4611686018427387920',
  startDate: '2026-12-02',
  endDate: '2026-12-02',
  generatedAt: '2026-12-02T15:10:00Z',
  definitionVersion: 'v2',
};
// This older period was regenerated later, so it comes first in the server's ID order.
const regenerated = {
  ...daily,
  reportId: '4611686018427387911',
  jobId: '4611686018427387921',
  startDate: '2026-12-01',
  endDate: '2026-12-01',
  generatedAt: '2026-12-02T15:20:00Z',
};
const weekly = {
  ...SALES_REPORT_META,
  reportId: SALES_REPORT_IDS.weekly,
  startDate: '2026-11-23',
  endDate: '2026-11-29',
  generatedAt: '2026-11-29T22:30:00Z',
  definitionVersion: 'v2',
};
const emptyDaily = {
  ...daily,
  reportId: SALES_REPORT_IDS.emptyDaily,
  jobId: '4611686018427387922',
};

function salesCurrency(
  currency,
  dailyNetSales,
  { grossAmount = 0, refundedAmount = 0, previousGrossAmount = 0, paymentMethods = [] } = {},
) {
  // One synthetic order per observed day. A previous-period-only currency still has a section.
  const orderCount = dailyNetSales.length;
  const previousOrderCount = previousGrossAmount > 0 ? 1 : 0;
  const netAmount = grossAmount - refundedAmount;
  const cancelled = refundedAmount > 0 ? 1 : 0;
  const change = (value, previous) => ({
    difference: value - previous,
    rate: previous === 0 ? null : (value - previous) / previous,
  });
  return {
    currency,
    totals: {
      orderCount,
      grossAmount,
      refundedAmount,
      netAmount,
      averageOrderAmount: orderCount === 0 ? null : grossAmount / orderCount,
      cancellationOrderCount: cancelled,
      returnOrderCount: 0,
      cancellationRate: orderCount === 0 ? null : cancelled / orderCount,
      returnRate: orderCount === 0 ? null : 0,
    },
    comparison: {
      previousOrderCount,
      previousGrossAmount,
      previousNetAmount: previousGrossAmount,
      orderCount: change(orderCount, previousOrderCount),
      grossAmount: change(grossAmount, previousGrossAmount),
      netAmount: change(netAmount, previousGrossAmount),
    },
    shippingScopes:
      orderCount === 0
        ? []
        : [{ shippingScope: 'DOMESTIC', orderCount, grossAmount, refundedAmount, netAmount }],
    topProducts: [],
    categories: [],
    paymentMethods,
    dailyNetSales,
  };
}

function salesDetail(meta, previousStartDate, previousEndDate, observations) {
  return {
    ...meta,
    notices: baseSnapshot.notices,
    result: {
      ...baseSnapshot,
      periodType: meta.periodType.code,
      startDate: meta.startDate,
      endDate: meta.endDate,
      previousStartDate,
      previousEndDate,
      ...observations,
    },
  };
}

const salesLists = {
  noReports: {},
  stored: { DAILY: [regenerated, daily], WEEKLY: [weekly] },
  dailyOnly: { DAILY: [regenerated, daily] },
  emptyDaily: { DAILY: [emptyDaily] },
  forbidden: { DAILY: 403, WEEKLY: [weekly] },
  expiredDaily: { DAILY: 401, WEEKLY: [weekly] },
};
const salesDetails = new Map([
  [
    daily.reportId,
    salesDetail(daily, '2026-12-01', '2026-12-01', {
      missingDates: [],
      currencies: [
        salesCurrency('KRW', [{ date: '2026-12-02', netAmount: 0 }], {
          grossAmount: 5_000,
          refundedAmount: 5_000,
        }),
        salesCurrency('USD', [], { previousGrossAmount: 125 }),
      ],
    }),
  ],
  [
    weekly.reportId,
    salesDetail(weekly, '2026-11-16', '2026-11-22', {
      previousMissingDateCount: 7,
      // November 25 has a payment-method approval and no daily net sales summary.
      missingDates: ['2026-11-24', '2026-11-27', '2026-11-28', '2026-11-29'],
      currencies: [
        salesCurrency(
          'KRW',
          [
            { date: '2026-11-23', netAmount: 4_000 },
            { date: '2026-11-26', netAmount: 5_000 },
          ],
          {
            grossAmount: 9_000,
            paymentMethods: [{ method: 'CARD', approvalCount: 1, grossApprovedAmount: 3_000 }],
          },
        ),
      ],
    }),
  ],
  [
    emptyDaily.reportId,
    salesDetail(emptyDaily, '2026-12-01', '2026-12-01', {
      previousMissingDateCount: 1,
      sourceDefinitionVersions: [],
      missingDates: ['2026-12-02'],
      currencies: [],
    }),
  ],
]);

const scheduledDaily = {
  ...salesDetails.get(daily.reportId),
  reportId: SALES_REPORT_IDS.scheduledDaily,
  source: { code: 'SCHEDULED', name: '정기 생성', description: '정기 작업에서 만들었습니다.' },
  jobId: '4611686018427387923',
};
salesDetails.set(scheduledDaily.reportId, scheduledDaily);

function json(response, status, body) {
  response.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
  response.end(JSON.stringify(body));
}

const errors = {
  401: { code: 'SECURITY_001', message: 'Synthetic session expired' },
  403: { code: 'SECURITY_005', message: 'Synthetic report access denied' },
  503: { code: 'GATEWAY_002', message: 'Synthetic service unavailable' },
};

function envelope(status, body) {
  const error = errors[status];
  return {
    dataHeader: {
      success: status === 200,
      resultCode: error?.code ?? null,
      resultMessage: error?.message ?? null,
      fieldErrors: null,
    },
    dataBody: body,
  };
}

function emptyPage(size) {
  return { contents: [], page: 0, size: Number(size), totalElements: 0, totalPages: 0 };
}

function visitSummary(pageViews, visits) {
  return {
    pageViews,
    visits,
    averageDwellSeconds: null,
    pages: [
      {
        page: { code: 'HOME', name: '메인', description: '' },
        views: pageViews,
        visits,
        averageDwellSeconds: null,
      },
    ],
  };
}

export async function startHomeMetricsGateway() {
  const tokens = new Map(
    ['ADMIN', 'MANAGER', 'STAFF'].map((role) => {
      const claims = Buffer.from(JSON.stringify({ sub: '501', role })).toString('base64url');
      return [role, ['e30', claims, `fixture-${randomUUID()}`].join('.')];
    }),
  );
  const roleByBearer = new Map([...tokens].map(([role, token]) => [`Bearer ${token}`, role]));
  const reads = [];
  const problems = [];
  let mode = 'regular';
  let salesMode = 'noReports';
  let observationMode = 'NOT_RUN';
  let observationResponse;
  let weeklyOrderResponse;

  const server = createServer(async (request, response) => {
    const endpoint = `${request.method} ${request.url}`;
    const url = new URL(request.url, `http://${LOOPBACK}`);
    const { pathname, searchParams } = url;
    const role = roleByBearer.get(request.headers.authorization);
    const ok = (body) => json(response, 200, envelope(200, body));
    const read = (body, status) => {
      reads.push({ url, status, role });
      json(response, status, envelope(status, status === 200 ? body : null));
    };

    try {
      assert.equal(request.method, 'GET', endpoint);
      if (pathname === '/actuator/health') return json(response, 200, { status: 'UP' });
      assert.ok(role, `${endpoint} bearer`);
      assert.equal(request.headers.cookie, undefined, `${endpoint} cookie`);

      if (pathname === VISIT_SUMMARY) {
        const today = searchParams.get('from') === '2026-12-03';
        const summary = today ? visitSummary(7, 0) : visitSummary(42, mode === 'zero' ? 0 : 5);
        const unavailable =
          mode === 'unavailable' || (!today && mode === 'weeklyVisitsUnavailable');
        return read(summary, unavailable ? 503 : 200);
      }
      if (pathname === ORDERS) {
        const size = searchParams.get('size');
        // HomeTasks reads the same endpoint with a status filter.
        if (searchParams.has('status')) return ok(emptyPage(size));
        const weeklyCount = size === '1' && searchParams.get('from') === '2026-11-29T15:00:00Z';
        if (weeklyCount && weeklyOrderResponse) {
          const { arrived, release } = weeklyOrderResponse;
          weeklyOrderResponse = undefined;
          arrived.resolve();
          return read(emptyPage(size), await release.promise);
        }
        return read(emptyPage(size), mode === 'unavailable' && weeklyCount ? 503 : 200);
      }

      if (pathname === SALES_REPORT_OBSERVATION) {
        assert.notEqual(role, 'STAFF', endpoint);
        assert.deepEqual([...searchParams], [['period', 'DAILY']], endpoint);
        if (observationResponse) {
          const { arrived, release } = observationResponse;
          observationResponse = undefined;
          arrived.resolve();
          await release.promise;
        }
        if (typeof observationMode === 'number') return read(null, observationMode);
        return read(
          {
            periodType: scheduledDaily.periodType,
            startDate: scheduledDaily.startDate,
            endDate: scheduledDaily.endDate,
            status: { code: observationMode, name: '', description: '' },
            reportId: observationMode === 'GENERATED' ? scheduledDaily.reportId : null,
            jobId: observationMode === 'NOT_RUN' ? null : scheduledDaily.jobId,
            sourceFailureDate:
              observationMode === 'SOURCE_UNAVAILABLE' ? scheduledDaily.startDate : null,
          },
          200,
        );
      }
      if (pathname === SALES_REPORTS) {
        const periodType = searchParams.get('periodType');
        assert.ok(periodType === 'DAILY' || periodType === 'WEEKLY', endpoint);
        const contents = salesLists[salesMode][periodType] ?? [];
        if (typeof contents === 'number') return read(null, contents);
        return read(
          {
            ...emptyPage(searchParams.get('size')),
            contents,
            totalElements: contents.length,
            totalPages: contents.length > 0 ? 1 : 0,
          },
          200,
        );
      }
      if (pathname.startsWith(SALES_REPORTS + '/')) {
        const reportId = pathname.slice(SALES_REPORTS.length + 1);
        const detail = salesDetails.get(reportId);
        assert.ok(detail, endpoint);
        return read(detail, salesMode === 'forbidden' && reportId === weekly.reportId ? 403 : 200);
      }

      const jobId = pathname.slice('/api/v1/admin/jobs/'.length);
      if (
        pathname.startsWith('/api/v1/admin/jobs/') &&
        [daily.jobId, scheduledDaily.jobId].includes(jobId)
      ) {
        return ok({ jobId, status: { code: 'SUCCEEDED', name: '성공' } });
      }
      switch (pathname) {
        case VISIT_COUNTRIES:
          // The linked analytics page still opens when its separate country read is disabled.
          return read(null, 404);
        case '/api/v1/admin/analytics/products/top':
        case '/api/v1/admin/analytics/referrers':
        case '/api/v1/admin/analytics/utm':
          return ok([]);
        case '/api/v1/admin/notifications':
        case '/api/v1/admin/stocks/low':
        case '/api/v1/admin/support/conversations':
          return ok(emptyPage(searchParams.get('size') ?? 20));
        case '/api/v1/admin/stocks/reorder-suggestions':
          return ok({ calculatedAt: null, stale: false });
        case '/api/v1/admin/onboarding/me':
          return ok({
            tours: [
              {
                guideKey: 'console',
                guideVersion: 1,
                status: { code: 'COMPLETED', name: '완료', description: '' },
                currentStep: null,
                finishedAt: '2026-12-01T00:00:00Z',
              },
            ],
            tasks: [],
          });
        case '/api/v1/admin/notifications/unread-count':
          return ok({ count: 0 });
        case '/api/v1/admin/notifications/stream':
          response.writeHead(200, {
            'Content-Type': 'text/event-stream',
            'Cache-Control': 'no-store',
          });
          response.write(': fixture\n\n');
          return;
        default:
          assert.fail(`Unexpected gateway request: ${endpoint}`);
      }
    } catch (cause) {
      problems.push(cause.message);
      response.writeHead(500).end();
    }
  });

  server.listen(0, LOOPBACK);
  await once(server, 'listening');
  return {
    origin: `http://${LOOPBACK}:${server.address().port}`,
    reads,
    tokenFor(role) {
      const token = tokens.get(role);
      assert.ok(token, 'Unknown synthetic operator role');
      return token;
    },
    holdWeeklyOrderCount() {
      assert.equal(weeklyOrderResponse, undefined, 'A weekly order response is already held');
      const arrived = Promise.withResolvers();
      const release = Promise.withResolvers();
      weeklyOrderResponse = { arrived, release };
      return {
        arrived: arrived.promise,
        release(status) {
          if (weeklyOrderResponse?.release === release) weeklyOrderResponse = undefined;
          release.resolve(status);
        },
      };
    },
    setMode(nextMode) {
      mode = nextMode;
    },
    holdObservation() {
      assert.equal(observationResponse, undefined, 'A report observation response is already held');
      const arrived = Promise.withResolvers();
      const release = Promise.withResolvers();
      observationResponse = { arrived, release };
      return {
        arrived: arrived.promise,
        release() {
          if (observationResponse?.release === release) observationResponse = undefined;
          release.resolve();
        },
      };
    },
    setObservationMode(nextMode) {
      observationMode = nextMode;
    },
    setSalesMode(nextMode) {
      salesMode = nextMode;
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
      assert.deepEqual(problems, [], 'Unexpected gateway traffic');
    },
  };
}

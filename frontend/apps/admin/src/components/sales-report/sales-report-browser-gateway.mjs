import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { createServer } from 'node:http';
import { SALES_REPORT_META, salesReportResult } from '../../lib/sales-report/test-fixtures.ts';

export const REPORT_API = '/api/v1/admin/reports/sales';
export const REPORT_IDS = { v1: SALES_REPORT_META.reportId, v2: '4611686018427387914' };

const base = salesReportResult();
const [krw, usd] = base.currencies;
const noPreviousKrw = {
  previousOrderCount: 0,
  previousGrossAmount: 0,
  previousNetAmount: 0,
  orderCount: { difference: 2, rate: null },
  grossAmount: { difference: 12_000, rate: null },
  netAmount: { difference: 9_000, rate: null },
};

const currencies = [
  {
    ...krw,
    totals: { ...krw.totals, cancellationRate: 0.5, returnRate: 0 },
    comparison: noPreviousKrw,
    shippingScopes: [
      {
        shippingScope: 'DOMESTIC',
        orderCount: 1,
        grossAmount: 7_000,
        refundedAmount: 2_000,
        netAmount: 5_000,
      },
      {
        shippingScope: 'INTERNATIONAL',
        orderCount: 1,
        grossAmount: 5_000,
        refundedAmount: 1_000,
        netAmount: 4_000,
      },
    ],
  },
  {
    ...usd,
    totals: {
      orderCount: 1,
      grossAmount: 125,
      refundedAmount: 125,
      netAmount: 0,
      averageOrderAmount: 125,
      cancellationOrderCount: 1,
      returnOrderCount: 0,
      cancellationRate: 1,
      returnRate: 0,
    },
    comparison: {
      previousOrderCount: 1,
      previousGrossAmount: 125,
      previousNetAmount: 125,
      orderCount: { difference: 0, rate: 0 },
      grossAmount: { difference: 0, rate: 0 },
      netAmount: { difference: -125, rate: -1 },
    },
    shippingScopes: [
      {
        shippingScope: 'INTERNATIONAL',
        orderCount: 1,
        grossAmount: 125,
        refundedAmount: 125,
        netAmount: 0,
      },
    ],
    paymentMethods: [{ method: 'PAYPAL', approvalCount: 1, grossApprovedAmount: 125 }],
  },
];

// November 16 includes a recorded USD zero after a full refund. November 22 has only KRW.
const dailyNetSales = {
  KRW: [
    { date: '2026-11-16', netAmount: 4_000 },
    { date: '2026-11-22', netAmount: 5_000 },
  ],
  USD: [{ date: '2026-11-16', netAmount: 0 }],
};
const snapshot = {
  ...base,
  currencies,
  previousMissingDateCount: 6,
  missingDates: ['2026-11-17', '2026-11-18', '2026-11-19', '2026-11-20', '2026-11-21'],
};

const reports = new Map(
  Object.entries(REPORT_IDS).map(([definitionVersion, reportId]) => {
    const v2 = definitionVersion === 'v2';
    return [
      REPORT_API + '/' + reportId,
      {
        ...SALES_REPORT_META,
        reportId,
        definitionVersion,
        jobId: null,
        notices: snapshot.notices,
        result: v2
          ? {
              ...snapshot,
              currencies: currencies.map((section) => ({
                ...section,
                dailyNetSales: dailyNetSales[section.currency],
              })),
            }
          : snapshot,
      },
    ];
  }),
);
function json(response, data) {
  response.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
  response.end(JSON.stringify(data));
}

export async function startReportGateway() {
  // The unsigned synthetic claim only selects the console role. The fixture authenticates the bearer.
  const claims = Buffer.from(JSON.stringify({ sub: '501', role: 'MANAGER' })).toString('base64url');
  const token = ['e30', claims, 'fixture-' + randomUUID()].join('.');
  const reportReads = [];
  const problems = [];
  const server = createServer((request, response) => {
    const endpoint = request.method + ' ' + request.url;
    const ok = (dataBody) => json(response, { dataHeader: { success: true }, dataBody });
    try {
      assert.equal(request.method, 'GET', endpoint);
      if (request.url === '/actuator/health') return json(response, { status: 'UP' });
      assert.ok(request.headers.authorization === 'Bearer ' + token, endpoint + ': missing bearer');
      assert.equal(request.headers.cookie, undefined, endpoint + ': forwarded cookie');

      if (reports.has(request.url)) {
        reportReads.push(request.url);
        return ok(reports.get(request.url));
      }

      // The console shell stays mounted while the report loads.
      switch (new URL(request.url, 'http://127.0.0.1').pathname) {
        case '/api/v1/admin/onboarding/me':
          return ok({
            tours: [
              {
                guideKey: 'console',
                guideVersion: 1,
                status: { code: 'COMPLETED', name: '완료', description: '' },
                currentStep: null,
                finishedAt: '2026-11-23T22:00:00Z',
              },
            ],
            tasks: [],
          });
        case '/api/v1/admin/notifications/unread-count':
          return ok({ count: 0 });
        case '/api/v1/admin/notifications':
          return ok({ contents: [], page: 0, size: 20, totalElements: 0, totalPages: 0 });
        case '/api/v1/admin/notifications/stream':
          response.writeHead(200, {
            'Content-Type': 'text/event-stream',
            'Cache-Control': 'no-store',
          });
          response.write(': fixture\n\n');
          return;
        default:
          assert.fail('Unexpected fixture request: ' + endpoint);
      }
    } catch (cause) {
      problems.push(cause.message);
      response.writeHead(500).end();
    }
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return {
    origin: 'http://127.0.0.1:' + server.address().port,
    token,
    reportReads,
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
      assert.deepEqual(problems, [], 'Fixture rejected unexpected gateway traffic');
    },
  };
}

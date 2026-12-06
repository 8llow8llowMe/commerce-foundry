import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const LOOPBACK = '127.0.0.1';
export const VISIT_SUMMARY = '/api/v1/admin/analytics/summary';
export const ORDERS = '/api/v1/admin/orders';

function json(response, status, body) {
  response.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
  response.end(JSON.stringify(body));
}

function envelope(status, body) {
  return {
    dataHeader: {
      success: status === 200,
      resultCode: status === 200 ? null : 'GATEWAY_002',
      resultMessage: status === 200 ? null : 'Synthetic service unavailable',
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
  const role = Buffer.from(JSON.stringify({ sub: '501', role: 'ADMIN' })).toString('base64url');
  const token = ['e30', role, `fixture-${randomUUID()}`].join('.');
  const reads = [];
  const problems = [];
  let mode = 'regular';

  const server = createServer((request, response) => {
    const endpoint = `${request.method} ${request.url}`;
    const url = new URL(request.url, `http://${LOOPBACK}`);
    const { pathname, searchParams } = url;
    const ok = (body) => json(response, 200, envelope(200, body));
    const metric = (body, fail) => {
      const status = fail ? 503 : 200;
      reads.push({ url, status });
      json(response, status, envelope(status, fail ? null : body));
    };

    try {
      assert.equal(request.method, 'GET', endpoint);
      if (pathname === '/actuator/health') return json(response, 200, { status: 'UP' });
      assert.ok(request.headers.authorization === `Bearer ${token}`, `${endpoint} bearer`);
      assert.equal(request.headers.cookie, undefined, `${endpoint} cookie`);

      if (pathname === VISIT_SUMMARY) {
        const today = searchParams.get('from') === '2026-12-03';
        const summary = today ? visitSummary(7, 0) : visitSummary(42, mode === 'zero' ? 0 : 5);
        return metric(summary, mode === 'unavailable');
      }
      if (pathname === ORDERS) {
        const size = searchParams.get('size');
        // HomeTasks reads the same endpoint with a status filter.
        if (searchParams.has('status')) return ok(emptyPage(size));
        const weeklyCount = size === '1' && searchParams.get('from') === '2026-11-29T15:00:00Z';
        return metric(emptyPage(size), mode === 'unavailable' && weeklyCount);
      }

      switch (pathname) {
        case '/api/v1/admin/analytics/products/top':
        case '/api/v1/admin/analytics/referrers':
        case '/api/v1/admin/analytics/utm':
          return ok([]);
        case '/api/v1/admin/notifications':
        case '/api/v1/admin/reports/sales':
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
    token,
    setMode(nextMode) {
      mode = nextMode;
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

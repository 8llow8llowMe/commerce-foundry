import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const VISIT_API = '/api/v1/admin/analytics';
export const BREAKDOWNS = ['summary', 'referrers', 'utm', 'countries'];

function pageRow(code, views, visits, averageDwellSeconds) {
  return {
    page: { code, name: code, description: '' },
    views,
    visits,
    averageDwellSeconds,
  };
}

function report(pageViews, visits, averageDwellSeconds, campaign, countries) {
  return {
    summary: {
      pageViews,
      visits,
      averageDwellSeconds,
      pages: pageViews ? [pageRow('HOME', pageViews, visits, averageDwellSeconds)] : [],
    },
    referrers: visits ? [{ host: 'search.example.kr', visits }] : [],
    utm: campaign ? [campaign] : [],
    countries,
  };
}

// Each period supplies the documented #226 response fields and synthetic traffic labels.
const reports = {
  initial: {
    summary: {
      pageViews: 1200,
      visits: 87,
      averageDwellSeconds: 0,
      pages: [pageRow('PRODUCT_DETAIL', 700, 61, null), pageRow('HOME', 500, 26, 0)],
    },
    referrers: [
      { host: 'search.example.kr', visits: 61 },
      { host: null, visits: 20 },
      { host: '*', visits: 6 },
    ],
    utm: [{ source: 'newsletter', medium: null, campaign: 'winter-sale', visits: 12 }],
  },
  held: report(
    812,
    27,
    52,
    { source: 'paid', medium: 'social', campaign: 'summer-sale', visits: 19 },
    { totalVisits: 23, rows: [{ countryCode: 'JP', visits: 23 }] },
  ),
  latest: report(
    345,
    34,
    24,
    { source: 'newsletter', medium: 'email', campaign: 'winter-sale', visits: 29 },
    {
      totalVisits: 30,
      rows: [
        { countryCode: 'KR', visits: 13 },
        { countryCode: 'AU', visits: 5 },
        { countryCode: null, visits: 12 },
      ],
    },
  ),
  retry: report(
    567,
    56,
    16,
    { source: 'newsletter', medium: 'email', campaign: 'winter-sale', visits: 39 },
    { totalVisits: 42, rows: [{ countryCode: 'US', visits: 42 }] },
  ),
  empty: report(0, 0, null, null, { totalVisits: 0, rows: [] }),
};

function json(response, status, envelope) {
  response.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
  response.end(JSON.stringify(envelope));
}

function envelope(status, dataBody, code = null) {
  const success = status === 200;
  return {
    dataHeader: {
      success,
      resultCode: code,
      resultMessage: success ? null : 'Synthetic gateway failure',
      fieldErrors: null,
    },
    dataBody: success ? dataBody : null,
  };
}

export async function startVisitGateway() {
  // The console reads the unsigned role claim. The fixture requires the exact synthetic bearer.
  const claims = Buffer.from(JSON.stringify({ sub: '501', role: 'ADMIN' })).toString('base64url');
  const token = ['e30', claims, 'fixture-' + randomUUID()].join('.');
  const scenarios = new Map();
  const reads = [];
  const problems = [];
  const heldEndpoints = new Set();
  const heldArrived = Promise.withResolvers();
  const heldReleased = Promise.withResolvers();
  const retries = new Map(
    ['referrers', 'countries'].map((section) => [
      section,
      { arrived: Promise.withResolvers(), released: Promise.withResolvers() },
    ]),
  );

  const server = createServer(async (request, response) => {
    const endpoint = request.method + ' ' + request.url;
    const ok = (body) => json(response, 200, envelope(200, body));
    try {
      assert.equal(request.method, 'GET', endpoint);
      if (request.url === '/actuator/health') return json(response, 200, { status: 'UP' });
      assert.ok(request.headers.authorization === 'Bearer ' + token, endpoint + ': missing bearer');
      assert.equal(request.headers.cookie, undefined, endpoint + ': forwarded cookie');

      const url = new URL(request.url, 'http://127.0.0.1');
      if (url.pathname.startsWith(VISIT_API + '/')) {
        const section = url.pathname.slice(VISIT_API.length + 1);
        const scenario = scenarios.get(url.search);
        assert.ok(scenario, 'Unexpected analytics period: ' + endpoint);
        assert.ok(
          section === 'products/top' || BREAKDOWNS.includes(section),
          'Unexpected analytics endpoint: ' + endpoint,
        );

        const finished = Promise.withResolvers();
        const read = {
          path: request.url,
          section,
          scenario,
          sent: null,
          finished: finished.promise,
        };
        response.once('close', () => finished.resolve('closed'));
        reads.push(read);
        if (scenario === 'held' && BREAKDOWNS.includes(section)) {
          heldEndpoints.add(section);
          if (heldEndpoints.size === BREAKDOWNS.length) heldArrived.resolve();
          await heldReleased.promise;
        }

        let status = 200;
        let code = null;
        if (scenario === 'denied' && section === 'summary') {
          status = 403;
          code = 'SECURITY_005';
        }
        if (scenario === 'initial' && section === 'countries') {
          status = 404;
          code = 'COMMON_001';
        }
        const retry = retries.get(section);
        if (scenario === 'retry' && retry) {
          if (reads.filter((other) => other.path === read.path).length === 1) {
            status = 503;
            code = section === 'countries' ? 'VISIT_ANALYTICS_004' : 'FIXTURE_UNAVAILABLE';
          } else {
            retry.arrived.resolve();
            await retry.released.promise;
          }
        }

        response.once('finish', () => {
          read.sent = status;
          finished.resolve(status);
        });
        if (response.destroyed) return;
        const body =
          section === 'products/top' ? [] : (reports[scenario] ?? reports.empty)[section];
        return json(response, status, envelope(status, body, code));
      }

      // Background console requests also stay on the loopback fixture.
      switch (url.pathname) {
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
    reads,
    register(scenario, period) {
      const query = '?' + new URLSearchParams(period).toString();
      assert.ok(!scenarios.has(query), 'Duplicate fixture period: ' + query);
      scenarios.set(query, scenario);
    },
    heldArrived: heldArrived.promise,
    releaseHeld: heldReleased.resolve,
    retryArrived: (section) => retries.get(section).arrived.promise,
    releaseRetry: (section) => retries.get(section).released.resolve(),
    async close() {
      heldReleased.resolve();
      for (const retry of retries.values()) retry.released.resolve();
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
      assert.deepEqual(problems, [], 'Fixture rejected unexpected gateway traffic');
    },
  };
}

// frontend/ 에서 pnpm --filter @cf/admin build 뒤 실행한다. Node 24와 로컬 Chromium이 필요하다.
// driver_dir=$(mktemp -d)
// npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.62.1
// NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//   node --test apps/admin/src/components/support/ConversationDailyMetrics.browser.mjs
// 포트 3475가 사용 중이면 CF_SUPPORT_METRICS_PORT로 다른 로컬 포트를 지정한다.

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { resolve } from 'node:path';
import { after, before, test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { holdResponse, LOOPBACK, operatorCookie } from './conversation-refresh-browser-gateway.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const port = Number(process.env.CF_SUPPORT_METRICS_PORT ?? 3475);
assert.ok(Number.isInteger(port) && port > 0 && port <= 65535, 'Invalid CF_SUPPORT_METRICS_PORT');
const origin = `http://${LOOPBACK}:${port}`;
const pageUrl = `${origin}/support/conversations/metrics`;
const path = '/api/v1/admin/support/metrics';
const stalePeriod = { from: '2024-01-03', to: '2024-01-04' };
const mixedPeriod = { from: '2024-02-08', to: '2024-02-13' };
const limitedPeriod = { from: '2024-03-01', to: '2024-03-02' };
const target = (period) => `${path}?${new URLSearchParams({ ...period, groupBy: 'DAY' })}`;

const unsupplied = {
  unconfirmedClosureCount: null,
  abandonedCount: null,
  automaticResolutionRate: null,
  recontactRate: null,
};
const noLedger = { status: 'UNAVAILABLE', capturedAt: null, groups: null };
const group = {
  feature: 'support-faq',
  provider: null,
  model: 'synthetic-model',
  costCurrency: 'USD',
  measuredTokens: null,
  settledCostMicros: 0,
  measuredCostMicros: null,
  estimatedSettledCostMicros: null,
  pendingEstimateMicros: 1,
};
const capturedAt = '2024-02-09T16:30:00.123456Z';
const observed = {
  status: 'OBSERVED',
  capturedAt,
  groups: [
    group,
    {
      ...group,
      provider: 'synthetic-provider',
      settledCostMicros: 1_234_567,
      measuredCostMicros: 1_000_000,
      estimatedSettledCostMicros: 234_567,
      pendingEstimateMicros: null,
    },
  ],
};

function missing(metricDate) {
  return {
    metricDate,
    asOf: null,
    receivedCount: null,
    handoffRequestedCount: null,
    handoffRate: null,
    terminalCount: null,
    resolvedCount: null,
    closedCount: null,
    unconfirmedAiClosureCandidateCount: null,
    ...unsupplied,
    aiUsage: { status: 'NOT_AGGREGATED', groups: null, capturedAt: null },
  };
}

function stored(metricDate, aiUsage, overrides = {}) {
  return {
    metricDate,
    asOf: `${metricDate}T15:00:00Z`,
    receivedCount: 0,
    handoffRequestedCount: 0,
    handoffRate: null,
    terminalCount: 0,
    resolvedCount: 0,
    closedCount: 0,
    unconfirmedAiClosureCandidateCount: 0,
    ...unsupplied,
    aiUsage,
    ...overrides,
  };
}

const body = (period, days) => ({ ...period, zone: 'Asia/Seoul', days });
const mixedBody = body(mixedPeriod, [
  missing('2024-02-08'),
  stored('2024-02-09', observed),
  stored(
    '2024-02-10',
    { status: 'UNOBSERVED', capturedAt: null, groups: [] },
    { asOf: '2024-02-10T14:59:59.999999Z', receivedCount: 5, handoffRate: 0 },
  ),
  stored('2024-02-11', noLedger, {
    receivedCount: 8,
    handoffRequestedCount: 2,
    handoffRate: 0.25,
    terminalCount: 3,
    resolvedCount: 1,
    closedCount: 2,
    automaticResolutionRate: 0.3333,
    automaticResolution: {
      status: 'OBSERVED',
      observationDays: 7,
      maturedTerminalCount: 3,
      confirmedResolutionCount: 1,
      rate: 0.3333,
    },
  }),
  stored('2024-02-12', {
    ...observed,
    groups: [
      { ...group, model: 'synthetic-first-valid-group' },
      { ...group, model: 'synthetic-invalid-group', measuredCostMicros: undefined },
    ],
  }),
]);
const held = holdResponse({
  dataBody: body(stalePeriod, [
    stored(stalePeriod.from, {
      ...observed,
      groups: [{ ...group, model: 'synthetic-stale-model' }],
    }),
  ]),
});

function respond(res, { dataBody = null, status = 200, code = null, headers = {} }) {
  res.writeHead(status, {
    'content-type': 'application/json',
    'cache-control': 'no-store',
    ...headers,
  });
  res.end(JSON.stringify({ dataHeader: { success: status < 400, resultCode: code }, dataBody }));
}

function emptyPeriod(requestUrl) {
  const from = requestUrl.searchParams.get('from');
  const to = requestUrl.searchParams.get('to');
  const days = [];
  const date = new Date(`${from}T00:00:00Z`);
  while (date.toISOString().slice(0, 10) < to) {
    days.push(missing(date.toISOString().slice(0, 10)));
    date.setUTCDate(date.getUTCDate() + 1);
  }
  return body({ from, to }, days);
}

const requests = [];
const plans = [
  [stalePeriod, held],
  [mixedPeriod, { dataBody: mixedBody }],
  [mixedPeriod, { status: 503, code: 'SUPPORT_504' }],
  [mixedPeriod, { dataBody: mixedBody }],
  [limitedPeriod, { status: 429, code: 'GATEWAY_006', headers: { 'retry-after': '2' } }],
  [limitedPeriod, { dataBody: body(limitedPeriod, [stored(limitedPeriod.from, noLedger)]) }],
  [limitedPeriod, { status: 403, code: 'SECURITY_005' }],
];
const gateway = createServer((req, res) => {
  const { method, url, headers } = req;
  if (method === 'GET' && url === '/api/v1/admin/onboarding/me') {
    return respond(res, {
      dataBody: {
        tours: [
          {
            guideKey: 'console',
            guideVersion: 1,
            status: { code: 'COMPLETED', name: '완료' },
            currentStep: null,
            finishedAt: '2024-01-01T00:00:00Z',
          },
        ],
        tasks: [],
      },
    });
  }
  const requestUrl = new URL(url, origin);
  if (requestUrl.pathname !== path) return respond(res, { status: 404 });

  const bearer = headers.authorization === `Bearer ${operatorCookie(origin).value}`;
  requests.push({ method, target: url, bearer, cookie: headers.cookie ?? null });
  if (!bearer) return respond(res, { status: 401 });
  if (method !== 'GET') return respond(res, { status: 405 });
  if (requests.length === 1) return respond(res, { dataBody: emptyPeriod(requestUrl) });
  const [expectedPeriod, plan] = plans.shift() ?? [];
  if (!plan || url !== target(expectedPeriod)) return respond(res, { status: 500 });
  if (plan.send) {
    void plan.send(res);
    return;
  }
  respond(res, plan);
});

let runtime;
let next;
let browser;

function withDeadline(promise, seconds, message) {
  return Promise.race([
    promise,
    delay(seconds * 1000, null, { ref: false }).then(() => assert.fail(message)),
  ]);
}

before(async () => {
  const listening = once(gateway, 'listening');
  gateway.listen(0, LOOPBACK);
  await listening;
  const app = resolve(import.meta.dirname, '../../..');
  runtime = await mkdtemp(resolve(tmpdir(), 'cf-support-metrics-'));
  const standalone = resolve(runtime, 'apps/admin');
  await cp(resolve(app, '.next/standalone'), runtime, { recursive: true, verbatimSymlinks: true });
  await cp(resolve(app, '.next/static'), resolve(standalone, '.next/static'), { recursive: true });
  next = spawn(process.execPath, ['server.js'], {
    cwd: standalone,
    env: {
      HOSTNAME: LOOPBACK,
      PORT: String(port),
      GATEWAY_URL: `http://${LOOPBACK}:${gateway.address().port}`,
      NEXT_TELEMETRY_DISABLED: '1',
    },
    stdio: ['ignore', 'pipe', 'inherit'],
  });
  const ready = Promise.withResolvers();
  let output = '';
  next.stdout.on('data', (chunk) => {
    output += chunk;
    if (output.includes('Ready in')) ready.resolve();
  });
  next.once('error', ready.reject);
  next.once('exit', (code) => ready.reject(new Error(`어드민 실행 종료 (${code})\n${output}`)));
  await withDeadline(ready.promise, 30, '어드민 시작 시간 초과');
  browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });
});

after(async () => {
  try {
    await browser?.close();
  } finally {
    try {
      if (next?.pid && next.exitCode === null && next.signalCode === null) {
        const stopped = once(next, 'exit');
        next.kill();
        await stopped;
      }
    } finally {
      if (gateway.listening) {
        const closed = once(gateway, 'close');
        gateway.close();
        gateway.closeAllConnections();
        await closed;
      }
      if (runtime) await rm(runtime, { recursive: true, force: true });
    }
  }
});

function metricsResponse(page, expectedTarget) {
  const response = page.waitForResponse(
    (result) => result.request().method() === 'GET' && result.url() === origin + expectedTarget,
  );
  void response.catch(() => {});
  return response;
}

async function assertResponse(result, status, code = null) {
  const response = await result;
  assert.equal(response.status(), status);
  assert.equal(await response.headerValue('cache-control'), 'private, no-store');
  if (code !== null) assert.equal((await response.json()).dataHeader.resultCode, code);
  return response;
}

async function submitPeriod(page, period) {
  await page.getByLabel('시작일 (포함)').fill(period.from);
  await page.getByLabel('종료일 (제외)').fill(period.to);
  await page.getByRole('button', { name: '조회', exact: true }).click();
}

test(
  '상담·원장 상태를 구분하고 늦은 기간 응답, 503·429 재조회, 403을 처리한다',
  { timeout: 60_000 },
  async () => {
    const context = await browser.newContext({
      serviceWorkers: 'block',
      timezoneId: 'America/Los_Angeles',
    });
    context.setDefaultTimeout(10_000);
    await context.route('**/*', (route) => {
      const url = new URL(route.request().url());
      return url.origin !== origin || url.pathname === '/api/v1/admin/notifications/stream'
        ? route.abort()
        : route.continue();
    });
    await context.addCookies([operatorCookie(origin)]);
    try {
      const page = await context.newPage();
      await page.clock.install();
      const seen = [];
      page.on('request', (request) => {
        if (new URL(request.url()).pathname === path) seen.push(request);
      });
      assert.equal((await page.goto(pageUrl)).status(), 200);
      const emptyNotice = page
        .getByRole('status')
        .getByText('선택한 기간에 저장된 집계가 없습니다.');
      await emptyNotice.waitFor();
      const metrics = page.getByRole('region', { name: '일별 지표 표' });
      const costs = page.getByRole('region', { name: '일별 AI 비용 표' });
      assert.equal(await metrics.count(), 0);
      assert.equal(await costs.count(), 0);

      await submitPeriod(page, stalePeriod);
      await withDeadline(
        held.arrived,
        8,
        '이전 기간 요청이 합성 게이트웨이에 도착하지 않았습니다.',
      );
      const old = seen.at(-1);
      assert.equal(old?.url(), origin + target(stalePeriod));
      const canceled = page.waitForEvent('requestfailed', (request) => request === old);
      void canceled.catch(() => {});
      await page.getByRole('status').getByText('불러오는 중…').waitFor();
      assert.equal(await metrics.count(), 0);

      const mixed = metricsResponse(page, target(mixedPeriod));
      await submitPeriod(page, mixedPeriod);
      await assertResponse(mixed, 200);
      await metrics.getByRole('cell', { name: '미집계', exact: true }).waitFor();
      const row = (day) => metrics.getByRole('row').filter({ hasText: day });
      const cells = (day) => row(day).getByRole('cell').allTextContents();
      assert.deepEqual(await cells('2024-02-09'), [
        '2024-02-09T15:00:00Z',
        '0',
        '0',
        '미산출',
        '0',
        '0',
        '0',
        '0',
        '미제공',
        '미제공',
        '미산출',
      ]);
      await row('2024-02-10').getByText('부분 집계', { exact: true }).waitFor();
      assert.deepEqual((await cells('2024-02-10')).slice(1, 4), ['5', '0', '0%']);
      assert.deepEqual((await cells('2024-02-11')).slice(1, 7), ['8', '2', '25%', '3', '1', '2']);
      assert.equal((await cells('2024-02-11')).at(-1), '33.33%고객 확인 1 / 종료 3');

      await costs.getByRole('cell', { name: '미집계', exact: true }).waitFor();
      await costs.getByText(capturedAt, { exact: true }).waitFor();
      const groupRow = (model) =>
        costs
          .getByRole('row')
          .filter({ has: page.getByRole('rowheader', { name: model, exact: true }) });
      const providerRow = (name) =>
        groupRow('synthetic-model').filter({
          has: page.getByRole('rowheader', { name, exact: true }),
        });
      await providerRow('미기록').waitFor();
      await providerRow('synthetic-provider').waitFor();
      assert.deepEqual(
        (await providerRow('미기록').getByRole('cell').allTextContents()).slice(-4),
        ['0.000000 USD', '미관측', '미관측', '0.000001 USD'],
      );
      assert.deepEqual(
        await providerRow('synthetic-provider').getByRole('cell').allTextContents(),
        ['1.234567 USD', '1.000000 USD', '0.234567 USD', '미관측'],
      );
      const unobserved = costs.getByRole('row').filter({ hasText: '2024-02-10' });
      await unobserved.getByText('비용 미관측 · 보존된 호출 기록 없음').waitFor();
      await unobserved.getByText('조회 시점에 보존된 원장 확인', { exact: true }).waitFor();
      assert.equal(await costs.getByText('비용 조회 불가', { exact: true }).count(), 2);
      assert.equal(await groupRow('synthetic-first-valid-group').count(), 0);

      held.release();
      assert.equal(
        await withDeadline(held.finished, 8, '이전 기간의 느린 응답이 끝나지 않았습니다.'),
        200,
      );
      assert.equal((await canceled).failure()?.errorText, 'net::ERR_ABORTED');
      assert.equal(await old.response(), null);
      assert.equal(await row(stalePeriod.from).count(), 0);
      assert.equal(await groupRow('synthetic-stale-model').count(), 0);
      assert.deepEqual((await cells('2024-02-10')).slice(1, 4), ['5', '0', '0%']);

      const query = page.getByRole('button', { name: '조회', exact: true });
      const failure = metricsResponse(page, target(mixedPeriod));
      await query.click();
      await assertResponse(failure, 503, 'SUPPORT_504');
      const failureNotice = page
        .getByRole('alert')
        .getByText('불러오지 못했습니다. 잠시 후 다시 시도해 주세요.');
      await failureNotice.waitFor();
      assert.equal(await metrics.count(), 0);
      assert.equal(await costs.count(), 0);

      const retry = metricsResponse(page, target(mixedPeriod));
      await page.getByRole('button', { name: '다시 불러오기', exact: true }).click();
      await assertResponse(retry, 200);
      await providerRow('synthetic-provider').waitFor();
      assert.equal(await query.evaluate((button) => button === document.activeElement), true);
      assert.equal(await failureNotice.count(), 0);

      const deniedNotice = page.getByRole('status').getByText('이 기능을 사용할 권한이 없습니다.');
      const limitedTarget = target(limitedPeriod);
      const beforeLimit = { browser: seen.length, gateway: requests.length };
      const limited = metricsResponse(page, limitedTarget);
      await submitPeriod(page, limitedPeriod);
      const limitedResponse = await assertResponse(limited, 429, 'GATEWAY_006');
      assert.equal(await limitedResponse.headerValue('retry-after'), '2');
      await failureNotice.waitFor();
      const periodLabel = page.getByText(
        `조회 기간 (서울) ${limitedPeriod.from} ~ ${limitedPeriod.to} 직전`,
        { exact: true },
      );
      await periodLabel.waitFor();
      const startDate = page.getByLabel('시작일 (포함)');
      assert.equal(await startDate.inputValue(), limitedPeriod.from);
      assert.equal(await page.getByLabel('종료일 (제외)').inputValue(), limitedPeriod.to);
      assert.equal(await emptyNotice.count(), 0);
      assert.equal(await deniedNotice.count(), 0);
      assert.equal(await metrics.count(), 0);
      assert.equal(await costs.count(), 0);

      await page.clock.runFor(3_000);
      await failureNotice.waitFor();
      assert.deepEqual(
        seen.slice(beforeLimit.browser).map((request) => request.url()),
        [origin + limitedTarget],
      );
      assert.deepEqual(
        requests.slice(beforeLimit.gateway).map((request) => request.target),
        [limitedTarget],
      );

      await startDate.fill('2024-02-29');
      const recovered = metricsResponse(page, limitedTarget);
      await page.getByRole('button', { name: '다시 불러오기', exact: true }).click();
      await assertResponse(recovered, 200);
      await row(limitedPeriod.from).waitFor();
      assert.deepEqual((await cells(limitedPeriod.from)).slice(1, 4), ['0', '0', '미산출']);
      await costs
        .getByRole('row')
        .filter({ hasText: limitedPeriod.from })
        .getByText('비용 조회 불가', { exact: true })
        .waitFor();
      assert.equal(await row('2024-02-11').count(), 0);
      assert.equal(await groupRow('synthetic-model').count(), 0);
      assert.equal(await periodLabel.count(), 1);
      assert.equal(await failureNotice.count(), 0);

      await startDate.fill(limitedPeriod.from);
      const denied = metricsResponse(page, limitedTarget);
      await query.click();
      await assertResponse(denied, 403, 'SECURITY_005');
      await deniedNotice.waitFor();
      assert.equal(await metrics.count(), 0);
      assert.equal(await costs.count(), 0);
      assert.equal(await query.count(), 0);
      assert.equal(page.url(), pageUrl);

      const initialQuery = new URL(seen[0].url()).searchParams;
      const targets = [
        target({ from: initialQuery.get('from'), to: initialQuery.get('to') }),
        target(stalePeriod),
        ...Array(3).fill(target(mixedPeriod)),
        ...Array(3).fill(limitedTarget),
      ];
      assert.deepEqual(
        seen.map((request) => [request.method(), request.url()]),
        targets.map((url) => ['GET', origin + url]),
      );
      assert.deepEqual(
        requests,
        targets.map((url) => ({ method: 'GET', target: url, bearer: true, cookie: null })),
      );
    } finally {
      held.release();
      await context.close();
    }
  },
);

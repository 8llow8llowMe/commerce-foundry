// frontend/ 에서 pnpm --filter @cf/admin build 뒤 실행한다. Node 24와 로컬 Chromium이 필요하다.
// driver_dir=$(mktemp -d)
// npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.62.1
// NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//   node --test apps/admin/src/components/home/HomeMetrics.browser.mjs
// 포트 3225를 사용 중이면 CF_HOME_METRICS_PORT로 다른 로컬 포트를 지정한다.

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { basename, resolve } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  LOOPBACK,
  ORDERS,
  startHomeMetricsGateway,
  VISIT_SUMMARY,
} from './home-metrics-browser-gateway.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const port = Number(process.env.CF_HOME_METRICS_PORT ?? 3225);
assert.ok(Number.isInteger(port) && port > 0 && port <= 65535, 'Invalid CF_HOME_METRICS_PORT');
const origin = `http://${LOOPBACK}:${port}`;

// UTC still says Wednesday. The console's calendar is already on Thursday in Seoul.
const now = '2026-12-02T15:30:00Z';
const today = { from: '2026-12-03', to: '2026-12-03' };
const week = { from: '2026-11-30', to: '2026-12-03' };
const weeklyOrderBounds = { from: '2026-11-29T15:00:00Z', to: '2026-12-03T15:00:00Z' };
const todayOrderBounds = { ...weeklyOrderBounds, from: '2026-12-02T15:00:00Z' };
const todayVisits = '오늘 방문(유입)';
const weeklyVisits = '이번 주 방문(유입)';
const weeklyOrders = '이번 주 주문';
const retry = '핵심 지표 다시 불러오기';
const failedMetric = '불러오지 못했습니다. 아래 버튼으로 다시 불러와 주세요.';

function startAdmin(standalone, gatewayOrigin) {
  const clock = new URL('./home-metrics-browser-clock.mjs', import.meta.url);
  const processReady = Promise.withResolvers();
  const child = spawn(process.execPath, ['--import', clock.href, 'server.js'], {
    cwd: standalone,
    env: {
      HOSTNAME: LOOPBACK,
      PORT: String(port),
      GATEWAY_URL: gatewayOrigin,
      NEXT_TELEMETRY_DISABLED: '1',
      TZ: 'UTC',
      CF_HOME_METRICS_NOW: now,
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let logs = '';
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (chunk) => {
      logs = (logs + chunk).slice(-8_000);
      if (logs.includes('Ready in')) processReady.resolve();
    });
  }
  child.once('error', processReady.reject);
  const closed = new Promise((done) => {
    child.once('close', (code, signal) => {
      done();
      processReady.reject(new Error(`Next exited (${code ?? signal})\n${logs}`));
    });
  });
  return {
    ready: () =>
      Promise.race([
        processReady.promise,
        delay(30_000, null, { ref: false }).then(() =>
          assert.fail(`Next startup timed out\n${logs}`),
        ),
      ]),
    async close() {
      child.kill('SIGTERM');
      await Promise.race([closed, delay(5_000, null, { ref: false })]);
      if (child.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      await closed;
    },
  };
}

function metricRow(metrics, label) {
  return metrics
    .locator('dl > div')
    .filter({ has: metrics.page().getByText(label, { exact: true }) });
}

async function expectVisibleText(container, name) {
  await container.getByText(name, { exact: true }).waitFor({ state: 'visible' });
}

function assertHomeReads(reads, status) {
  function queries(pathname) {
    return reads
      .filter((read) => read.url.pathname === pathname)
      .sort((a, b) => a.url.searchParams.get('from')?.localeCompare(b.url.searchParams.get('from')))
      .map(({ url, status }) => ({ search: [...url.searchParams].sort(), status }));
  }
  const query = (params, status) => ({ search: Object.entries(params).sort(), status });
  assert.deepEqual(queries(VISIT_SUMMARY), [query(week, status), query(today, status)]);
  assert.deepEqual(queries(ORDERS), [
    query({ ...weeklyOrderBounds, page: '0', size: '1' }, status),
    query({ ...todayOrderBounds, page: '0', size: '1' }, 200),
  ]);
}

function assertPath(url, pathname, params) {
  assert.equal(url.pathname, pathname);
  assert.deepEqual([...url.searchParams].sort(), Object.entries(params).sort());
}

async function openHome(page, gateway, status = 200) {
  const started = gateway.reads.length;
  assert.equal((await page.goto(origin)).status(), 200);
  const metrics = page.getByRole('region', { name: '핵심 지표', exact: true });
  await metrics.getByRole('link', { name: `${weeklyOrders} 목록 보기`, exact: true }).waitFor();
  assertHomeReads(gateway.reads.slice(started), status);
  return metrics;
}

async function clickMetric(page, gateway, link, pathname, period, api, apiParams) {
  const href = await link.getAttribute('href');
  assert.ok(href);
  const target = new URL(href, origin);
  assert.equal(target.origin, origin);
  assertPath(target, pathname, period);

  const started = gateway.reads.length;
  const [response] = await Promise.all([
    page.waitForResponse((result) => new URL(result.url()).pathname === api),
    link.click(),
  ]);
  await page.waitForURL((url) => url.pathname === pathname);
  const navigated = new URL(page.url());
  assert.equal(navigated.origin, origin);
  assertPath(navigated, pathname, period);
  const proxyUrl = new URL(response.url());
  assert.equal(proxyUrl.origin, origin);
  assert.equal(response.request().method(), 'GET');
  assertPath(proxyUrl, api, apiParams);
  assert.equal(response.status(), 200);

  const reads = gateway.reads.slice(started).filter(({ url }) => url.pathname === api);
  assert.equal(reads.length, 1, `Gateway reads for ${api} after clicking ${href}`);
  assertPath(reads[0].url, api, apiParams);
  assert.equal(reads[0].status, response.status());
}

async function expectDates(form, from, to, period) {
  for (const [label, key] of [
    [from, 'from'],
    [to, 'to'],
  ]) {
    const field = form.getByLabel(label, { exact: true });
    await field.waitFor({ state: 'visible' });
    assert.equal(await field.inputValue(), period[key], label);
  }
}

test('어드민 홈 핵심 지표 링크와 조회 결과', { timeout: 120_000 }, async (t) => {
  const gateway = await startHomeMetricsGateway();
  let runtime;
  let admin;
  let browser;
  t.after(async () => {
    try {
      await browser?.close();
    } finally {
      try {
        await admin?.close();
      } finally {
        try {
          await gateway.close();
        } finally {
          if (runtime) await rm(runtime, { recursive: true, force: true });
        }
      }
    }
  });

  const app = resolve(import.meta.dirname, '../../..');
  runtime = await mkdtemp(resolve(tmpdir(), 'cf-home-metrics-'));
  const standalone = resolve(runtime, 'apps/admin');
  await cp(resolve(app, '.next/standalone'), runtime, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !basename(source).startsWith('.env'),
  });
  await cp(resolve(app, '.next/static'), resolve(standalone, '.next/static'), { recursive: true });
  await cp(resolve(app, 'public'), resolve(standalone, 'public'), { recursive: true });

  admin = startAdmin(standalone, gateway.origin);
  await admin.ready();
  browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });

  const blocked = [];
  async function withPage(run) {
    const context = await browser.newContext({ serviceWorkers: 'block', timezoneId: 'UTC' });
    try {
      context.setDefaultTimeout(10_000);
      await context.route(/^https?:\/\//, (route) => {
        const request = route.request();
        const url = new URL(request.url());
        if (url.origin === origin && ['GET', 'HEAD'].includes(request.method()))
          return route.continue();
        blocked.push(`${request.method()} ${url.origin}${url.pathname}`);
        return route.abort();
      });
      await context.addCookies([
        { name: 'cf_admin_at', value: gateway.token, url: origin, httpOnly: true, sameSite: 'Lax' },
      ]);
      const page = await context.newPage();
      await page.clock.setFixedTime(new Date(now));
      await run(page);
    } finally {
      await context.close();
    }
  }

  for (const [label, period, count, pageViews] of [
    [todayVisits, today, 0, 7],
    [weeklyVisits, week, 5, 42],
  ]) {
    await t.test(`${label} 링크가 한국 날짜를 방문 분석에 넘긴다`, () =>
      withPage(async (page) => {
        const metrics = await openHome(page, gateway);
        const row = metricRow(metrics, label);
        await expectVisibleText(row, `${count}회`);
        assert.match(await row.innerText(), new RegExp(`페이지 조회는 ${pageViews}회입니다`));
        assert.equal(await metrics.getByRole('button', { name: retry, exact: true }).count(), 0);
        const link = row.getByRole('link', { name: `${label} 방문 분석 보기`, exact: true });
        await clickMetric(page, gateway, link, '/analytics', period, VISIT_SUMMARY, period);

        const form = page.getByRole('form', { name: '기간 직접 고르기', exact: true });
        await expectDates(form, '시작일', '종료일', period);
        const summary = page.getByRole('region', { name: '방문 요약과 체류 시간', exact: true });
        await expectVisibleText(summary, '페이지 조회수');
        assert.deepEqual((await summary.locator('dl dd').allTextContents()).slice(0, 2), [
          String(pageViews),
          String(count),
        ]);
      }),
    );
  }

  await t.test('이번 주 주문 링크가 한국 날짜와 같은 UTC 범위로 주문 목록을 읽는다', () =>
    withPage(async (page) => {
      const metrics = await openHome(page, gateway);
      const row = metricRow(metrics, weeklyOrders);
      await expectVisibleText(row, '0건');
      assert.equal(await metrics.getByRole('button', { name: retry, exact: true }).count(), 0);
      const link = row.getByRole('link', { name: `${weeklyOrders} 목록 보기`, exact: true });
      await clickMetric(page, gateway, link, '/orders', week, ORDERS, {
        ...weeklyOrderBounds,
        page: '0',
        size: '20',
      });

      const filters = page.getByRole('search', { name: '주문 조건', exact: true });
      await expectDates(filters, '주문일 시작', '주문일 끝', week);
      await expectVisibleText(page.getByRole('main'), '조건에 맞는 주문이 없습니다.');
    }),
  );

  await t.test('오늘·이번 주 방문과 이번 주 주문의 조회 오류는 정상 집계의 0과 구분된다', () =>
    withPage(async (page) => {
      const zeroMetrics = [
        [todayVisits, '0회'],
        [weeklyVisits, '0회'],
        [weeklyOrders, '0건'],
      ];
      gateway.setMode('zero');
      const loaded = await openHome(page, gateway);
      for (const [label, zero] of zeroMetrics)
        await expectVisibleText(metricRow(loaded, label), zero);
      assert.equal(await loaded.getByRole('button', { name: retry, exact: true }).count(), 0);

      gateway.setMode('unavailable');
      const unavailable = await openHome(page, gateway, 503);
      for (const [label, zero] of zeroMetrics) {
        const row = metricRow(unavailable, label);
        await expectVisibleText(row, failedMetric);
        assert.equal(await row.getByText(zero, { exact: true }).count(), 0, label);
      }
      await unavailable.getByRole('button', { name: retry, exact: true }).waitFor();
      await expectVisibleText(metricRow(unavailable, '오늘 주문'), '0건');
    }),
  );

  assert.deepEqual(blocked, [], 'Requests outside the local read-only Admin origin');
});

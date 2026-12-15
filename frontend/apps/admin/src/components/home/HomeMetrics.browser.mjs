// frontend/ 에서 pnpm --filter @cf/admin build 뒤 실행한다. Node 24와 로컬 Chromium이 필요하다.
// driver_dir=$(mktemp -d)
// npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.62.1
// NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//   node --test apps/admin/src/components/home/HomeMetrics.browser.mjs
// 포트 3225를 사용 중이면 CF_HOME_METRICS_PORT로 다른 로컬 포트를 지정한다.

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createServer, request as httpRequest } from 'node:http';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { basename, resolve } from 'node:path';
import { json as readJson } from 'node:stream/consumers';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  LOOPBACK,
  ORDERS,
  SALES_REPORT_IDS,
  SALES_REPORT_OBSERVATION,
  SALES_REPORTS,
  startHomeMetricsGateway,
  VISIT_COUNTRIES,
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
const loadingMetric = '집계를 불러오는 중입니다.';
const failedMetric = '불러오지 못했습니다. 아래 버튼으로 다시 불러와 주세요.';
const questionPath = '/api/v1/admin/assistant/questions';
const questionId = '4611686018427387981';
const questionResult = '/assistant/questions/' + questionId;
const recheckedQuestionId = '4611686018427387983';
const recheckedQuestionResult = '/assistant/questions/' + recheckedQuestionId;
const questionPeriod = { code: 'WEEKLY', name: '주간', description: '' };
const questionStart = '2026-11-23';
const questionEnd = '2026-11-29';
const questionSourceJobId = '4611686018427387982';
const questionErrors = {
  403: { code: 'SECURITY_005', message: 'Synthetic intake access denied' },
  429: { code: 'GATEWAY_006', message: 'Synthetic intake limit' },
  503: { code: 'OPERATIONS_ASSISTANT_503', message: 'Synthetic question storage failure' },
};

async function startQuestionGateway(gateway) {
  const arrived = Promise.withResolvers();
  const release = Promise.withResolvers();
  const submissions = [];
  const resultReads = [];
  const observations = [];
  const problems = [];
  let submissionForbidden = false;
  let storageFailureStart = null;
  function reply(response, status, dataBody, headers = {}) {
    response.writeHead(status, {
      'Content-Type': 'application/json',
      'Cache-Control': 'no-store',
      ...headers,
    });
    response.end(
      JSON.stringify({
        dataHeader: {
          success: status < 400,
          resultCode: questionErrors[status]?.code ?? null,
          resultMessage: questionErrors[status]?.message ?? null,
          fieldErrors: null,
        },
        dataBody,
      }),
    );
  }
  const server = createServer(async (request, response) => {
    const url = new URL(request.url, gateway.origin);
    const { pathname } = url;
    try {
      const isWeeklyObservation =
        pathname === SALES_REPORT_OBSERVATION && url.searchParams.get('period') === 'WEEKLY';
      const isQuestion = pathname === questionPath || pathname.startsWith(questionPath + '/');
      if (isWeeklyObservation || isQuestion) {
        assert.ok(
          request.headers.authorization === 'Bearer ' + gateway.tokenFor('ADMIN'),
          'Question traffic must use the synthetic ADMIN session',
        );
        assert.equal(request.headers.cookie, undefined);
      }
      if (isWeeklyObservation) {
        assert.equal(request.method, 'GET');
        observations.push(url.search);
        return reply(response, 200, {
          periodType: questionPeriod,
          startDate: questionStart,
          endDate: questionEnd,
          status: { code: 'GENERATED' },
          reportId: SALES_REPORT_IDS.weekly,
          jobId: questionSourceJobId,
          sourceFailureDate: null,
        });
      }
      const activeQuestionId = storageFailureStart === null ? questionId : recheckedQuestionId;
      if (pathname === questionPath) {
        assert.equal(request.method, 'POST');
        assert.equal(url.search, '');
        const body = await readJson(request);
        const key = request.headers['idempotency-key'];
        assert.match(key, /^[0-9a-f-]{36}$/i);
        submissions.push({ body, key });
        if (submissionForbidden) return reply(response, 403, null);
        const attempt = submissions.length - (storageFailureStart ?? 0);
        if (attempt === 1) {
          if (storageFailureStart !== null) return reply(response, 503, null);
          arrived.resolve();
          await release.promise;
          return reply(response, 429, null, { 'Retry-After': '10' });
        }
        assert.equal(attempt, 2, 'Only one explicit retry is expected');
        return reply(response, 202, {
          questionId: activeQuestionId,
          replayed: false,
          periodType: questionPeriod,
          startDate: questionStart,
          endDate: questionEnd,
          zone: 'Asia/Seoul',
          currency: 'USD',
        });
      }
      if (isQuestion) {
        assert.equal(request.method, 'GET');
        resultReads.push(pathname);
        assert.equal(pathname, questionPath + '/' + activeQuestionId);
        assert.equal(submissions.length - (storageFailureStart ?? 0), 2);
        return reply(response, 200, {
          questionId: activeQuestionId,
          status: { code: 'SUCCEEDED' },
          retryScheduledAt: null,
          source: null,
        });
      }
      const upstream = httpRequest(
        gateway.origin,
        { path: request.url, method: request.method, headers: request.headers },
        (result) => {
          response.writeHead(result.statusCode, result.headers);
          result.pipe(response);
        },
      );
      upstream.on('error', () => response.destroy());
      response.on('close', () => upstream.destroy());
      request.pipe(upstream);
    } catch (cause) {
      problems.push(cause.message);
      response.writeHead(500).end();
    }
  });
  server.listen(0, LOOPBACK);
  await once(server, 'listening');
  return {
    origin: `http://${LOOPBACK}:${server.address().port}`,
    arrived: arrived.promise,
    release: release.resolve,
    submissions,
    resultReads,
    observations,
    forbidSubmissions() {
      submissionForbidden = true;
      return () => {
        submissionForbidden = false;
      };
    },
    failFirstQuestionWrite() {
      storageFailureStart = submissions.length;
      return () => {
        storageFailureStart = null;
      };
    },
    async close() {
      release.resolve();
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
      assert.deepEqual(problems, [], 'Unexpected question gateway traffic');
    },
  };
}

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

function expectHomeRead(arrived, label) {
  return Promise.race([
    arrived,
    delay(4_000, null, { ref: false }).then(() => assert.fail(`${label} read not received`)),
  ]);
}

function assertHomeReads(
  reads,
  status,
  weeklyVisitStatus = status,
  todayVisitStatus = weeklyVisitStatus,
) {
  function queries(pathname) {
    return reads
      .filter((read) => read.url.pathname === pathname)
      .sort((a, b) => a.url.searchParams.get('from')?.localeCompare(b.url.searchParams.get('from')))
      .map(({ url, status }) => ({ search: [...url.searchParams].sort(), status }));
  }
  const query = (params, status) => ({ search: Object.entries(params).sort(), status });
  assert.deepEqual(queries(VISIT_COUNTRIES), [], 'Home does not read countries');
  assert.deepEqual(queries(VISIT_SUMMARY), [
    query(week, weeklyVisitStatus),
    query(today, todayVisitStatus),
  ]);
  assert.deepEqual(queries(ORDERS), [
    query({ ...weeklyOrderBounds, page: '0', size: '1' }, status),
    query({ ...todayOrderBounds, page: '0', size: '1' }, 200),
  ]);
}

function assertPath(url, pathname, params) {
  assert.equal(url.pathname, pathname);
  assert.deepEqual([...url.searchParams].sort(), Object.entries(params).sort());
}

async function openMetrics(page) {
  assert.equal((await page.goto(origin)).status(), 200);
  return page.getByRole('region', { name: '핵심 지표', exact: true });
}

async function openHome(page, gateway, status = 200) {
  const started = gateway.reads.length;
  const metrics = await openMetrics(page);
  await metrics.getByRole('link', { name: `${weeklyOrders} 목록 보기`, exact: true }).waitFor();
  assertHomeReads(gateway.reads.slice(started), status);
  return metrics;
}

const dailyList = SALES_REPORTS + '?page=0&periodType=DAILY&size=10';
const weeklyList = SALES_REPORTS + '?page=0&periodType=WEEKLY&size=10';
const dailyDetail = SALES_REPORTS + '/' + SALES_REPORT_IDS.daily;
const weeklyDetail = SALES_REPORTS + '/' + SALES_REPORT_IDS.weekly;
const emptyDailyDetail = SALES_REPORTS + '/' + SALES_REPORT_IDS.emptyDaily;
const reportHref = (id) => '/reports/sales/' + id;
const isSalesApi = ({ pathname }) =>
  pathname !== SALES_REPORT_OBSERVATION &&
  (pathname === SALES_REPORTS || pathname.startsWith(SALES_REPORTS + '/'));

async function expectSalesLink(row, name, href) {
  const link = row.getByRole('link', { name, exact: true });
  await link.waitFor({ state: 'visible' });
  assert.equal(await link.getAttribute('href'), href);
}

async function expectReportGeneration(row, iso, local) {
  await expectVisibleText(row, '리포트 생성 시각 (한국 시간) · ' + local);
  assert.equal(await row.locator('time').getAttribute('datetime'), iso);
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
  let questions;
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
          await questions?.close();
        } finally {
          try {
            await gateway.close();
          } finally {
            if (runtime) await rm(runtime, { recursive: true, force: true });
          }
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

  questions = await startQuestionGateway(gateway);
  admin = startAdmin(standalone, questions.origin);
  await admin.ready();
  browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });

  const blocked = [];
  async function withPage(run, role = 'ADMIN', { allowQuestionSubmit = false } = {}) {
    const context = await browser.newContext({ serviceWorkers: 'block', timezoneId: 'UTC' });
    try {
      context.setDefaultTimeout(10_000);
      await context.route(/^https?:\/\//, (route) => {
        const request = route.request();
        const url = new URL(request.url());
        if (
          url.origin === origin &&
          (['GET', 'HEAD'].includes(request.method()) ||
            (allowQuestionSubmit && request.method() === 'POST' && url.pathname === questionPath))
        )
          return route.continue();
        blocked.push(`${request.method()} ${url.origin}${url.pathname}`);
        return route.abort();
      });
      await context.addCookies([
        {
          name: 'cf_admin_at',
          value: gateway.tokenFor(role),
          url: origin,
          httpOnly: true,
          sameSite: 'Lax',
        },
      ]);
      const page = await context.newPage();
      if (allowQuestionSubmit) await page.clock.install({ time: new Date(now) });
      else await page.clock.setFixedTime(new Date(now));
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
      const reload = unavailable.getByRole('button', { name: retry, exact: true });
      await reload.waitFor();
      assert.equal(await reload.count(), 1);
      await expectVisibleText(metricRow(unavailable, '오늘 주문'), '0건');
    }),
  );

  gateway.setMode('regular');

  await t.test('질문 접수가 제한되면 입력을 유지하고 명시적 재시도로 받은 ID만 연다', () =>
    withPage(
      async (page) => {
        const assistant = page.getByRole('region', { name: 'AI 운영 비서', exact: true });
        const intake = assistant.getByRole('form', { name: '운영 비서 질문 접수', exact: true });
        const lookup = assistant.getByRole('textbox', { name: '발급된 질문 ID', exact: true });
        const weekly = intake.getByRole('radio', { name: '지난주 순매출은 얼마였나요?' });
        const usd = intake.getByRole('radio', { name: '달러(USD)' });
        const send = intake.getByRole('button', { name: '질문 보내기', exact: true });
        const status = intake.getByRole('status');
        const browserPosts = [];
        page.on('request', (request) => {
          const url = new URL(request.url());
          if (url.origin === origin && url.pathname === questionPath && request.method() === 'POST')
            browserPosts.push(request);
        });

        try {
          assert.equal((await page.goto(origin)).status(), 200);
          await weekly.check();
          await usd.check();
          await lookup.fill('4611686018427387980');
          await send.focus();
          await page.keyboard.press('Enter');
          await expectHomeRead(questions.arrived, 'Question submission');
          await expectVisibleText(status, '질문을 보내는 중입니다.');
          assert.equal(await send.getAttribute('aria-disabled'), 'true');
          assert.equal(await send.evaluate((button) => button === document.activeElement), true);
          await page.keyboard.press('Enter');
          assert.equal(browserPosts.length, 1);

          await page.clock.pauseAt(new Date((await page.evaluate(() => Date.now())) + 1_000));
          const limited = page.waitForResponse(
            (response) =>
              response.url() === origin + questionPath && response.request().method() === 'POST',
          );
          questions.release();
          const response = await limited;
          assert.equal(response.status(), 429);
          assert.equal(response.headers()['retry-after'], '10');
          await expectVisibleText(status, '요청이 많습니다. 잠시 후 다시 보낼 수 있습니다.');
          assert.equal(await send.getAttribute('aria-disabled'), 'true');
          assert.equal(await weekly.isChecked(), true);
          assert.equal(await usd.isChecked(), true);
          assert.equal(await lookup.inputValue(), '4611686018427387980');
          assert.equal(await send.evaluate((button) => button === document.activeElement), true);
          await page.keyboard.press('Enter');
          assert.equal(browserPosts.length, 1);

          await page.clock.runFor(9_000);
          assert.equal(await send.getAttribute('aria-disabled'), 'true');
          assert.equal(browserPosts.length, 1);
          await page.clock.runFor(1_000);
          await expectVisibleText(status, '다시 보낼 수 있습니다.');
          await page.clock.runFor(5_000);
          assert.equal(await send.isEnabled(), true);
          assert.equal(await weekly.isChecked(), true);
          assert.equal(await usd.isChecked(), true);
          assert.equal(await lookup.inputValue(), '4611686018427387980');
          assert.equal(new URL(page.url()).pathname, '/');
          assert.equal(browserPosts.length, 1);
          assert.equal(questions.submissions.length, 1);
          assert.deepEqual(questions.resultReads, []);

          await page.clock.resume();
          await send.click();
          await page.waitForURL(origin + questionResult);
          await expectVisibleText(page.getByRole('main'), '질문 상태 완료.');
          assert.deepEqual(questions.observations, ['?period=WEEKLY']);
          assert.equal(browserPosts.length, 2);
          assert.equal(questions.submissions.length, 2);
          assert.deepEqual(questions.submissions[0].body, {
            periodType: 'WEEKLY',
            date: questionStart,
            currency: 'USD',
            sourceSalesReportJobId: questionSourceJobId,
          });
          assert.deepEqual(questions.submissions[1], questions.submissions[0]);
          assert.deepEqual([...new Set(questions.resultReads)], [questionPath + '/' + questionId]);
        } finally {
          questions.release();
        }
      },
      'ADMIN',
      { allowQuestionSubmit: true },
    ),
  );

  await t.test('질문 접수가 거절되면 안내에 초점을 옮기고 접수를 잠근다', (scenario) =>
    withPage(
      async (page) => {
        scenario.after(questions.forbidSubmissions());
        const submissionStart = questions.submissions.length;
        const resultReadStart = questions.resultReads.length;
        const questionRequests = [];
        page.on('request', (request) => {
          const url = new URL(request.url());
          if (
            url.origin === origin &&
            (url.pathname === questionPath ||
              url.pathname.startsWith(questionPath + '/') ||
              url.pathname.startsWith('/assistant/questions/'))
          ) {
            questionRequests.push(request.method() + ' ' + url.pathname);
          }
        });

        const assistant = page.getByRole('region', { name: 'AI 운영 비서', exact: true });
        const intake = assistant.getByRole('region', { name: '새 질문 접수', exact: true });
        const form = intake.getByRole('form', { name: '운영 비서 질문 접수', exact: true });
        const send = form.getByRole('button', { name: '질문 보내기', exact: true });
        assert.equal((await page.goto(origin)).status(), 200);
        await form.getByRole('radio', { name: '지난주 순매출은 얼마였나요?' }).check();
        assert.equal(await send.isEnabled(), true);
        await send.focus();

        const [response] = await Promise.all([
          page.waitForResponse(
            (response) =>
              response.url() === origin + questionPath && response.request().method() === 'POST',
          ),
          page.keyboard.press('Enter'),
        ]);
        assert.equal(response.status(), 403);
        assert.equal((await response.json()).dataHeader.resultCode, 'SECURITY_005');

        const notice = intake.getByRole('alert');
        await notice.and(page.locator(':focus')).waitFor();
        assert.equal(await notice.innerText(), '권한이 없어 처리하지 못했습니다.');
        assert.equal(await form.count(), 0);
        assert.equal(await intake.getByRole('button').count(), 0);
        await page.clock.runFor(10_000);
        assert.equal(await form.count(), 0);
        assert.equal(await intake.getByRole('button').count(), 0);
        await page.keyboard.press('Enter');

        assert.equal(page.url(), origin + '/');
        assert.deepEqual(questionRequests, ['POST ' + questionPath]);
        assert.equal(questions.submissions.length - submissionStart, 1);
        assert.deepEqual(questions.resultReads.slice(resultReadStart), []);
      },
      'ADMIN',
      { allowQuestionSubmit: true },
    ),
  );

  await t.test(
    '질문 저장 실패 후 명시적 재확인으로 같은 요청을 보내고 받은 ID만 연다',
    (scenario) =>
      withPage(
        async (page) => {
          scenario.after(questions.failFirstQuestionWrite());
          const submissionStart = questions.submissions.length;
          const observationStart = questions.observations.length;
          const resultReadStart = questions.resultReads.length;
          const browserPosts = [];
          const browserObservations = [];
          const resultPages = [];
          const browserResultReads = [];
          page.on('request', (request) => {
            const url = new URL(request.url());
            if (url.origin !== origin) return;
            if (url.pathname === questionPath && request.method() === 'POST') {
              browserPosts.push(request);
            }
            if (url.pathname === SALES_REPORT_OBSERVATION) browserObservations.push(url.search);
            if (url.pathname.startsWith('/assistant/questions/')) resultPages.push(url.pathname);
            if (url.pathname.startsWith(questionPath + '/')) browserResultReads.push(url.pathname);
          });

          async function submitAndWait(button) {
            const [response] = await Promise.all([
              page.waitForResponse(
                (response) =>
                  response.url() === origin + questionPath &&
                  response.request().method() === 'POST',
              ),
              button.click(),
            ]);
            return response;
          }

          const assistant = page.getByRole('region', { name: 'AI 운영 비서', exact: true });
          const intake = assistant.getByRole('form', { name: '운영 비서 질문 접수', exact: true });
          const weekly = intake.getByRole('radio', { name: '지난주 순매출은 얼마였나요?' });
          const usd = intake.getByRole('radio', { name: '달러(USD)' });
          const send = intake.getByRole('button', { name: '질문 보내기', exact: true });
          const recheck = intake.getByRole('button', { name: '접수 결과 다시 확인', exact: true });

          assert.equal((await page.goto(origin)).status(), 200);
          await weekly.check();
          await usd.check();
          await assistant
            .getByRole('textbox', { name: '발급된 질문 ID', exact: true })
            .fill(questionId);
          const failure = await submitAndWait(send);
          assert.equal(failure.status(), 503);
          assert.equal((await failure.json()).dataHeader.resultCode, 'OPERATIONS_ASSISTANT_503');
          await expectVisibleText(
            intake,
            '질문이 접수됐는지 확인하지 못했습니다. 접수 결과를 다시 확인해 주세요.',
          );
          assert.equal(await recheck.isEnabled(), true);
          await page.clock.runFor(10_000);
          assert.equal(await recheck.isEnabled(), true);
          assert.equal(await weekly.isChecked(), true);
          assert.equal(await usd.isChecked(), true);
          assert.equal(page.url(), origin + '/');
          assert.equal(browserPosts.length, 1);
          assert.equal(questions.submissions.length - submissionStart, 1);
          assert.deepEqual(questions.observations.slice(observationStart), ['?period=WEEKLY']);
          assert.deepEqual(resultPages, []);
          assert.deepEqual(browserResultReads, []);
          assert.deepEqual(questions.resultReads.slice(resultReadStart), []);

          const accepted = await submitAndWait(recheck);
          assert.equal(accepted.status(), 202);
          assert.equal((await accepted.json()).dataBody.questionId, recheckedQuestionId);
          await page.waitForURL(origin + recheckedQuestionResult);
          await expectVisibleText(page.getByRole('main'), '질문 상태 완료.');

          assert.equal(browserPosts.length, 2);
          const submissions = questions.submissions.slice(submissionStart);
          assert.equal(submissions.length, 2);
          assert.deepEqual(submissions[0].body, {
            periodType: 'WEEKLY',
            date: questionStart,
            currency: 'USD',
            sourceSalesReportJobId: questionSourceJobId,
          });
          assert.deepEqual(submissions[1], submissions[0]);
          assert.deepEqual(questions.observations.slice(observationStart), ['?period=WEEKLY']);
          assert.deepEqual(browserObservations, ['?period=WEEKLY']);
          assert.deepEqual([...new Set(resultPages)], [recheckedQuestionResult]);
          const resultEndpoint = questionPath + '/' + recheckedQuestionId;
          for (const pathname of browserResultReads) assert.equal(pathname, resultEndpoint);
          assert.deepEqual(
            [...new Set(questions.resultReads.slice(resultReadStart))],
            [resultEndpoint],
          );
        },
        'ADMIN',
        { allowQuestionSubmit: true },
      ),
  );

  await t.test('운영 비서는 질문 접수 칸과 리포트 조회·재조회 상태를 구분한다', () =>
    withPage(async (page) => {
      gateway.setObservationMode(503);
      const started = gateway.reads.length;
      const browserReads = [];
      page.on('request', (request) => {
        const { pathname } = new URL(request.url());
        if (pathname === SALES_REPORT_OBSERVATION || pathname.startsWith('/api/v1/admin/assistant'))
          browserReads.push(pathname);
      });

      const assistant = page.getByRole('region', { name: 'AI 운영 비서', exact: true });
      const intake = assistant.getByRole('region', { name: '새 질문 접수', exact: true });
      const lookup = assistant.getByRole('form', { name: '기존 질문 결과 조회', exact: true });
      const report = assistant.getByRole('region', { name: '최근 완료 일자의 정기 매출 리포트' });
      const reportStatus = report.getByRole('status');
      const refresh = report.getByRole('button', { name: '리포트 상태 다시 불러오기' });
      const send = intake.getByRole('button', { name: '질문 보내기', exact: true });
      const readFailure = '정기 매출 리포트 상태를 불러오지 못했습니다.';
      const initial = gateway.holdObservation();
      let retryObservation;

      try {
        assert.equal((await page.goto(origin, { waitUntil: 'commit' })).status(), 200);
        await expectHomeRead(initial.arrived, 'Initial report');
        await expectVisibleText(reportStatus, '정기 매출 리포트 상태를 불러오는 중입니다.');
        const initialStatus = await reportStatus.elementHandle();
        await send.waitFor({ state: 'visible' });
        await lookup.getByRole('textbox', { name: '발급된 질문 ID' }).waitFor();
        assert.equal(await intake.getByRole('textbox').count(), 0);
        assert.equal(await intake.getByRole('button').count(), 1);
        initial.release();
        await expectVisibleText(reportStatus, readFailure);
        assert.ok(initialStatus);
        assert.equal(
          await reportStatus.evaluate((node, initial) => node === initial, initialStatus),
          true,
        );

        gateway.setObservationMode('SOURCE_UNAVAILABLE');
        retryObservation = gateway.holdObservation();
        await refresh.focus();
        await page.keyboard.press('Enter');
        await expectHomeRead(retryObservation.arrived, 'Report retry');
        await expectVisibleText(reportStatus, '정기 매출 리포트 상태를 다시 불러오는 중입니다.');
        assert.equal(await reportStatus.getByText(readFailure).count(), 0);
        assert.equal(await refresh.getAttribute('aria-disabled'), 'true');
        assert.equal(await refresh.evaluate((button) => button === document.activeElement), true);
        await page.keyboard.press('Enter');
        await send.waitFor({ state: 'visible' });
        assert.equal(
          await lookup.getByRole('textbox', { name: '발급된 질문 ID' }).isEnabled(),
          true,
        );
        retryObservation.release();
        await expectVisibleText(reportStatus, '일별 집계 원천 조회 실패 기록이 있습니다.');
        assert.equal(await report.getByRole('link').count(), 0);
        assert.equal(await refresh.evaluate((button) => button === document.activeElement), true);

        gateway.setObservationMode('IN_PROGRESS');
        await refresh.click();
        await expectVisibleText(reportStatus, '정기 리포트 생성 작업이 대기 또는 실행 중입니다.');
        assert.equal(await report.getByRole('link').count(), 0);

        gateway.setObservationMode('GENERATED');
        await refresh.click();
        const detail = reportHref(SALES_REPORT_IDS.scheduledDaily);
        await expectSalesLink(report, '저장된 리포트 보기', detail);
        assert.equal(await reportStatus.getByRole('link').count(), 0);
        assert.equal(await report.locator('time').getAttribute('datetime'), '2026-12-02');
        await send.waitFor({ state: 'visible' });
        assert.equal(await assistant.getByRole('textbox').count(), 1);
        assert.deepEqual(
          gateway.reads
            .slice(started)
            .filter(({ url }) => url.pathname === SALES_REPORT_OBSERVATION)
            .map(({ status }) => status),
          [503, 200, 200, 200],
        );
        assert.deepEqual(browserReads, []);
        await clickMetric(
          page,
          gateway,
          report.getByRole('link', { name: '저장된 리포트 보기' }),
          detail,
          {},
          SALES_REPORTS + '/' + SALES_REPORT_IDS.scheduledDaily,
          {},
        );
        await expectVisibleText(page.getByRole('main'), '2026-12-02 ~ 2026-12-02');
        await expectVisibleText(page.getByRole('main'), '성공');
      } finally {
        initial.release();
        retryObservation?.release();
        gateway.setObservationMode('NOT_RUN');
      }
    }),
  );

  await t.test('리포트 재조회 중 이전 근거를 가리고 권한 거절이 오면 안내로 초점을 옮긴다', () =>
    withPage(async (page) => {
      gateway.setObservationMode('GENERATED');
      const started = gateway.reads.length;
      const assistant = page.getByRole('region', { name: 'AI 운영 비서', exact: true });
      const report = assistant.getByRole('region', { name: '최근 완료 일자의 정기 매출 리포트' });
      const reportStatus = report.getByRole('status');
      const refresh = report.getByRole('button', { name: '리포트 상태 다시 불러오기' });
      const detail = report.getByRole('link', { name: '저장된 리포트 보기' });
      let held;
      try {
        assert.equal((await page.goto(origin)).status(), 200);
        await detail.waitFor();
        gateway.setObservationMode(403);
        held = gateway.holdObservation();
        await refresh.focus();
        await page.keyboard.press('Enter');
        await expectHomeRead(held.arrived, 'Report retry');
        await expectVisibleText(reportStatus, '정기 매출 리포트 상태를 다시 불러오는 중입니다.');
        assert.equal(await detail.count(), 0);
        assert.equal(await report.locator('time').count(), 0);
        held.release();

        await expectVisibleText(reportStatus, '매출 리포트 조회 권한이 없습니다.');
        assert.equal(await refresh.count(), 0);
        assert.equal(await detail.count(), 0);
        assert.equal(await reportStatus.evaluate((node) => node === document.activeElement), true);
        await assistant
          .getByRole('button', { name: '질문 보내기', exact: true })
          .waitFor({ state: 'visible' });
        assert.deepEqual(
          gateway.reads
            .slice(started)
            .filter(({ url }) => url.pathname === SALES_REPORT_OBSERVATION)
            .map(({ status }) => status),
          [200, 403],
        );
      } finally {
        held?.release();
        gateway.setObservationMode('NOT_RUN');
      }
    }),
  );

  await t.test('리포트 재조회가 거절돼도 질문 ID 입력 초점과 값을 유지한다', () =>
    withPage(async (page) => {
      gateway.setObservationMode('GENERATED');
      const started = gateway.reads.length;
      const assistant = page.getByRole('region', { name: 'AI 운영 비서', exact: true });
      const lookup = assistant.getByRole('form', { name: '기존 질문 결과 조회', exact: true });
      const questionId = lookup.getByRole('textbox', { name: '발급된 질문 ID' });
      const report = assistant.getByRole('region', { name: '최근 완료 일자의 정기 매출 리포트' });
      const reportStatus = report.getByRole('status');
      const refresh = report.getByRole('button', { name: '리포트 상태 다시 불러오기' });
      const detail = report.getByRole('link', { name: '저장된 리포트 보기' });
      const evidence = report.locator('time');
      const partialId = '0012';
      let held;
      try {
        assert.equal((await page.goto(origin)).status(), 200);
        await expectSalesLink(
          report,
          '저장된 리포트 보기',
          reportHref(SALES_REPORT_IDS.scheduledDaily),
        );
        await evidence.waitFor({ state: 'visible' });
        assert.equal(await evidence.getAttribute('datetime'), '2026-12-02');
        await questionId.waitFor();

        gateway.setObservationMode(403);
        held = gateway.holdObservation();
        await refresh.focus();
        await page.keyboard.press('Enter');
        await expectHomeRead(held.arrived, 'Report retry');
        await expectVisibleText(reportStatus, '정기 매출 리포트 상태를 다시 불러오는 중입니다.');
        await page.keyboard.press('Shift+Tab');
        await page.keyboard.press('Shift+Tab');
        assert.equal(await questionId.evaluate((node) => node === document.activeElement), true);
        await page.keyboard.type(partialId);
        assert.equal(await questionId.inputValue(), partialId);
        held.release();

        await expectVisibleText(reportStatus, '매출 리포트 조회 권한이 없습니다.');
        assert.equal(await detail.count(), 0);
        assert.equal(await evidence.count(), 0);
        assert.equal(await refresh.count(), 0);
        // Check after the denial renders so deferred focus work cannot escape the assertion.
        await page.evaluate(
          () =>
            new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))),
        );
        assert.equal(await questionId.evaluate((node) => node === document.activeElement), true);
        assert.equal(await questionId.inputValue(), partialId);
        assert.deepEqual(
          gateway.reads
            .slice(started)
            .filter(({ url }) => url.pathname === SALES_REPORT_OBSERVATION)
            .map(({ status }) => status),
          [200, 403],
        );
      } finally {
        held?.release();
        gateway.setObservationMode('NOT_RUN');
      }
    }),
  );

  function withSalesReports(mode, expectedReads, run) {
    return withPage(async (page) => {
      gateway.setSalesMode(mode);
      const started = gateway.reads.length;
      const browserReads = [];
      page.on('request', (request) => {
        if (isSalesApi(new URL(request.url()))) browserReads.push(request.url());
      });
      await run(await openMetrics(page));

      const salesReads = gateway.reads
        .slice(started)
        .filter(({ url }) => isSalesApi(url))
        .map(({ url, status }) => {
          const params = new URLSearchParams(url.search);
          params.sort();
          return status + ' ' + url.pathname + (params.size ? '?' + params : '');
        });
      assert.deepEqual(salesReads.sort(), expectedReads.sort(), 'Next server sales reads');
      assert.deepEqual(browserReads, [], 'Browser sales API requests while displaying home');
    });
  }

  await t.test('한국 달력의 진행 중 기간과 종료된 리포트의 기간·순매출 기록을 구분한다', () =>
    withSalesReports(
      'stored',
      ['200 ' + dailyList, '200 ' + weeklyList, '200 ' + dailyDetail, '200 ' + weeklyDetail],
      async (metrics) => {
        const daily = metricRow(metrics, '어제 매출');
        await expectVisibleText(daily, '오늘 (한국 시간) · 2026-12-03 · 진행 중');
        await expectVisibleText(daily, '저장 리포트 기간 (한국 시간) · 2026-12-02');
        await expectReportGeneration(daily, '2026-12-02T15:10:00Z', '2026. 12. 3. 오전 12:10');
        await expectVisibleText(daily, '0원');
        assert.deepEqual(
          await daily.locator('dd').first().getByRole('listitem').allTextContents(),
          ['0원'],
        );
        await expectVisibleText(daily, 'KRW 일별 순매출 마지막 기록일 · 2026-12-02');
        await expectVisibleText(daily, 'USD 이 기간에 일별 순매출 기록 없음');
        await expectSalesLink(
          daily,
          '어제 매출 리포트 상세 보기',
          reportHref(SALES_REPORT_IDS.daily),
        );

        const weekly = metricRow(metrics, '지난주 매출');
        await expectVisibleText(
          weekly,
          '이번 주 (한국 시간, 월요일~오늘) · 2026-11-30 ~ 2026-12-03 · 진행 중',
        );
        await expectVisibleText(weekly, '저장 리포트 기간 (한국 시간) · 2026-11-23 ~ 2026-11-29');
        await expectReportGeneration(weekly, '2026-11-29T22:30:00Z', '2026. 11. 30. 오전 7:30');
        await expectVisibleText(weekly, '9,000원');
        const weeklyKrw = weekly.getByRole('listitem').filter({ hasText: /^KRW / });
        await weeklyKrw.waitFor({ state: 'visible' });
        assert.deepEqual((await weeklyKrw.innerText()).split('\n'), [
          'KRW 일별 순매출 마지막 기록일 · 2026-11-26',
          '일별 순매출 기록이 없는 날짜 · 2026-11-24, 2026-11-25, 2026-11-27, 2026-11-28, 2026-11-29',
        ]);
        await expectSalesLink(
          weekly,
          '지난주 매출 리포트 상세 보기',
          reportHref(SALES_REPORT_IDS.weekly),
        );
      },
    ),
  );

  await t.test('저장 리포트에 순매출 기록이 없는 경우와 저장 리포트가 없는 경우를 구분한다', () =>
    withSalesReports(
      'emptyDaily',
      ['200 ' + dailyList, '200 ' + weeklyList, '200 ' + emptyDailyDetail],
      async (metrics) => {
        const daily = metricRow(metrics, '어제 매출');
        await expectVisibleText(daily, '저장 리포트 기간 (한국 시간) · 2026-12-02');
        assert.equal(
          await daily.locator('dd').first().innerText(),
          '저장 리포트에서 확인할 수 있는 순매출 기록이 없습니다.',
        );
        await expectVisibleText(daily, '리포트에 기록이 없는 날짜 · 2026-12-02');
        await expectSalesLink(
          daily,
          '어제 매출 리포트 상세 보기',
          reportHref(SALES_REPORT_IDS.emptyDaily),
        );

        const weekly = metricRow(metrics, '최근 주간 매출');
        await expectSalesLink(
          weekly,
          '최근 주간 매출 매출 리포트 목록 보기',
          '/reports/sales?periodType=WEEKLY',
        );
        assert.equal(
          await weekly.locator('dd').first().innerText(),
          '저장된 주간 리포트가 없습니다. 매출 리포트 화면에서 만들 수 있습니다.',
        );
        assert.equal(await weekly.locator('time').count(), 0);
      },
    ),
  );

  await t.test(
    '게이트웨이에서 목록과 상세 조회를 거부하면 매출 금액·리포트 정보·링크를 숨긴다',
    () =>
      withSalesReports(
        'forbidden',
        ['403 ' + dailyList, '200 ' + weeklyList, '403 ' + weeklyDetail],
        async (metrics) => {
          for (const label of ['최근 일간 매출', '최근 주간 매출']) {
            const row = metricRow(metrics, label);
            await expectVisibleText(row, '조회 권한이 없습니다.');
            assert.deepEqual(await row.locator('dd').allTextContents(), ['조회 권한이 없습니다.']);
            assert.equal(await row.locator('a[href], time').count(), 0);
          }
        },
      ),
  );

  await t.test('매출 조회 한 건의 로그인 만료는 공통 로그인 안내와 다른 지표를 유지한다', () =>
    withSalesReports(
      'expiredDaily',
      ['401 ' + dailyList, '200 ' + weeklyList, '200 ' + weeklyDetail],
      async (metrics) => {
        const daily = metricRow(metrics, '최근 일간 매출');
        await expectVisibleText(daily, '로그인이 만료되었습니다. 다시 로그인해 주세요.');
        assert.equal(await daily.locator('a[href], time').count(), 0);
        await expectSalesLink(metrics, '다시 로그인', '/login');
        await expectVisibleText(metricRow(metrics, '지난주 매출'), '9,000원');
        await expectVisibleText(metricRow(metrics, '오늘 주문'), '0건');
      },
    ),
  );

  await t.test('한 지표를 기다리는 동안 정상·빈 결과와 다른 지표의 오류를 먼저 표시한다', () =>
    withPage(async (page) => {
      gateway.setMode('weeklyVisitsUnavailable');
      gateway.setSalesMode('dailyOnly');
      const initial = gateway.reads.length;
      const held = gateway.holdWeeklyOrderCount();
      const metrics = page.getByRole('region', { name: '핵심 지표', exact: true });
      const orders = metricRow(metrics, weeklyOrders);
      const visitsError = metricRow(metrics, weeklyVisits);
      const loading = orders.getByRole('status').getByText(loadingMetric);
      try {
        assert.equal((await page.goto(origin, { waitUntil: 'commit' })).status(), 200);
        await expectHomeRead(held.arrived, 'Weekly order');
        await loading.waitFor();
        await expectVisibleText(metricRow(metrics, '오늘 주문'), '0건');
        await expectVisibleText(metricRow(metrics, todayVisits), '0회');
        await expectVisibleText(metricRow(metrics, '어제 매출'), '0원');
        await expectVisibleText(
          metricRow(metrics, '최근 주간 매출'),
          '저장된 주간 리포트가 없습니다. 매출 리포트 화면에서 만들 수 있습니다.',
        );
        await expectVisibleText(visitsError, failedMetric);
        await metrics.getByRole('button', { name: retry, exact: true }).waitFor();
        assert.equal(await visitsError.getByText('0회', { exact: true }).count(), 0);
        assert.equal(await orders.locator('a[href], button').count(), 0);
        await loading.waitFor({ state: 'visible' });
      } finally {
        held.release(503);
      }

      await loading.waitFor({ state: 'hidden' });
      await expectVisibleText(orders, failedMetric);
      assert.equal(await orders.getByText('0건', { exact: true }).count(), 0);
      assertHomeReads(gateway.reads.slice(initial), 503, 503, 200);

      gateway.setMode('zero');
      const started = gateway.reads.length;
      const reload = metrics.getByRole('button', { name: retry, exact: true });
      assert.equal(await reload.count(), 1);
      await reload.click();
      await expectVisibleText(orders, '0건');
      await expectVisibleText(visitsError, '0회');
      await reload.waitFor({ state: 'hidden' });
      assertHomeReads(gateway.reads.slice(started), 200);
    }),
  );

  for (const role of ['MANAGER', 'STAFF']) {
    const allowedSales = role === 'MANAGER';
    await t.test(`${role}에게 허용된 지표만 조회하고 탐색 링크를 표시한다`, () =>
      withPage(async (page) => {
        gateway.setMode('regular');
        gateway.setSalesMode('stored');
        const started = gateway.reads.length;
        const browserMetricReads = [];
        page.on('request', (request) => {
          const url = new URL(request.url());
          if (
            url.pathname === VISIT_SUMMARY ||
            url.pathname === VISIT_COUNTRIES ||
            isSalesApi(url)
          ) {
            browserMetricReads.push(url.pathname);
          }
        });
        const held = gateway.holdWeeklyOrderCount();
        const metrics = page.getByRole('region', { name: '핵심 지표', exact: true });
        const weekly = metricRow(metrics, weeklyOrders);
        const daily = metricRow(metrics, allowedSales ? '어제 매출' : '최근 일간 매출');
        try {
          assert.equal((await page.goto(origin, { waitUntil: 'commit' })).status(), 200);
          await expectHomeRead(held.arrived, 'Weekly order');
          await expectVisibleText(metricRow(metrics, '오늘 주문'), '0건');
          for (const label of [todayVisits, weeklyVisits]) {
            const row = metricRow(metrics, label);
            await expectVisibleText(row, '조회 권한이 없습니다.');
            assert.equal(await row.locator('a[href]').count(), 0);
          }
          if (allowedSales) {
            await expectVisibleText(daily, '0원');
            await expectVisibleText(metricRow(metrics, '지난주 매출'), '9,000원');
          } else {
            for (const row of [daily, metricRow(metrics, '최근 주간 매출')]) {
              await expectVisibleText(row, '조회 권한이 없습니다.');
              assert.equal(await row.locator('a[href], time').count(), 0);
            }
          }
          await expectVisibleText(weekly.getByRole('status'), loadingMetric);
        } finally {
          held.release(200);
        }
        await expectVisibleText(weekly, '0건');
        const homeReads = gateway.reads.slice(started);
        assert.deepEqual(
          homeReads.filter(
            ({ url }) => url.pathname === VISIT_SUMMARY || url.pathname === VISIT_COUNTRIES,
          ),
          [],
        );
        assert.deepEqual(browserMetricReads, []);
        const assistant = page.getByRole('region', { name: 'AI 운영 비서', exact: true });
        await expectVisibleText(
          assistant,
          allowedSales
            ? '이 날짜의 정기 리포트와 날짜 지정 생성 작업 기록이 없습니다.'
            : '매출 리포트 조회 권한이 없습니다.',
        );
        assert.equal(
          await assistant.getByRole('textbox', { name: '발급된 질문 ID' }).count(),
          allowedSales ? 1 : 0,
        );
        assert.deepEqual(
          gateway.reads
            .slice(started)
            .filter(({ url }) => url.pathname === SALES_REPORT_OBSERVATION)
            .map((read) => read.role),
          allowedSales ? [role] : [],
        );
        const orderReads = homeReads.filter(({ url }) => url.pathname === ORDERS);
        assert.deepEqual(
          orderReads.map((read) => read.role),
          [role, role],
        );
        const salesReads = homeReads.filter(({ url }) => isSalesApi(url));
        assert.deepEqual(
          salesReads.map((read) => read.role),
          allowedSales ? Array(4).fill(role) : [],
        );

        const clickStarted = gateway.reads.length;
        const destination = allowedSales ? dailyDetail : ORDERS;
        if (allowedSales) {
          await clickMetric(
            page,
            gateway,
            daily.getByRole('link', { name: '어제 매출 리포트 상세 보기', exact: true }),
            reportHref(SALES_REPORT_IDS.daily),
            {},
            destination,
            {},
          );
          await expectVisibleText(page.getByRole('main'), '2026-12-02 ~ 2026-12-02');
        } else {
          await clickMetric(
            page,
            gateway,
            metricRow(metrics, '오늘 주문').getByRole('link'),
            '/orders',
            today,
            destination,
            { ...todayOrderBounds, page: '0', size: '20' },
          );
          const filters = page.getByRole('search', { name: '주문 조건', exact: true });
          await expectDates(filters, '주문일 시작', '주문일 끝', today);
        }
        const detailReads = gateway.reads
          .slice(clickStarted)
          .filter(({ url }) => url.pathname === destination);
        assert.deepEqual(
          detailReads.map((read) => read.role),
          [role],
        );
      }, role),
    );
  }

  assert.deepEqual(blocked, [], 'Requests outside the allowed local Admin routes');
});

// frontend/ 에서 pnpm --filter @cf/admin build 뒤 실행한다. Node 24와 로컬 Chromium이 필요하다.
// driver_dir=$(mktemp -d)
// npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.62.1
// NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//   node --test apps/admin/src/components/sales-report/SalesReportNotification.browser.mjs
// 포트 3226을 사용 중이면 CF_REPORT_NOTIFICATION_PORT로 다른 로컬 포트를 지정한다.

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { basename, resolve } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  API,
  JOB_HREF,
  JOB_NAME,
  LOOPBACK,
  NOTICE_TITLE,
  NOTIFICATION_ID,
  OPERATOR_HEADER,
  OPERATOR_ID,
  RECEIPT,
  REPORT_HREF,
  SELECTED_DATE,
  startReportNotificationGateway,
} from './sales-report-notification-browser-gateway.mjs';
import { SALES_REPORT_ID } from '../../lib/sales-report/test-fixtures.ts';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const port = Number(process.env.CF_REPORT_NOTIFICATION_PORT ?? 3226);
assert.ok(
  Number.isInteger(port) && port > 0 && port <= 65535,
  'Invalid CF_REPORT_NOTIFICATION_PORT',
);
const origin = `http://${LOOPBACK}:${port}`;

function startAdmin(standalone, gatewayOrigin) {
  const ready = Promise.withResolvers();
  const child = spawn(process.execPath, ['server.js'], {
    cwd: standalone,
    env: {
      HOSTNAME: LOOPBACK,
      PORT: String(port),
      GATEWAY_URL: gatewayOrigin,
      NEXT_TELEMETRY_DISABLED: '1',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let logs = '';
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (chunk) => {
      logs = (logs + chunk).slice(-8_000);
      if (logs.includes('Ready in')) ready.resolve();
    });
  }
  child.once('error', ready.reject);
  const closed = new Promise((done) => {
    child.once('close', (code, signal) => {
      done();
      ready.reject(new Error(`Next exited (${code ?? signal})\n${logs}`));
    });
  });
  return {
    logs: () => logs,
    ready: () =>
      Promise.race([
        ready.promise,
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

function apiResponse(page, path, method = 'GET') {
  return page.waitForResponse(
    (response) => response.url() === origin + path && response.request().method() === method,
  );
}

async function envelope(response, status = 200) {
  assert.equal(response.status(), status, response.url());
  const { dataHeader, dataBody } = await response.json();
  assert.equal(dataHeader.success, true, response.url());
  return dataBody;
}

test(
  '매출 리포트 수동 생성 후 다른 화면에서 완료 알림으로 저장 리포트를 연다 (#221)',
  {
    timeout: 90_000,
  },
  async (t) => {
    const gateway = await startReportNotificationGateway();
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
    runtime = await mkdtemp(resolve(tmpdir(), 'cf-report-notification-'));
    const standalone = resolve(runtime, 'apps/admin');
    await cp(resolve(app, '.next/standalone'), runtime, {
      recursive: true,
      verbatimSymlinks: true,
      filter: (source) => !basename(source).startsWith('.env'),
    });
    await cp(resolve(app, '.next/static'), resolve(standalone, '.next/static'), {
      recursive: true,
    });
    await cp(resolve(app, 'public'), resolve(standalone, 'public'), { recursive: true });

    admin = startAdmin(standalone, gateway.origin);
    await admin.ready();
    browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
      args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
    });
    const context = await browser.newContext({ serviceWorkers: 'block' });
    const blocked = [];
    await context.route(/^https?:\/\//, (route) => {
      const request = route.request();
      const url = new URL(request.url());
      const method = request.method();
      const safeRead = method === 'GET' || method === 'HEAD';
      const testWrite =
        method === 'POST' && [API.register, API.read].includes(url.pathname + url.search);
      if (url.origin === origin && (safeRead || testWrite)) return route.continue();
      blocked.push(`${method} ${url.origin}${url.pathname}`);
      return route.abort();
    });
    await context.routeWebSocket('**/*', (route) => {
      blocked.push('WebSocket ' + route.url());
      return route.close();
    });
    await context.addCookies([
      { name: 'cf_admin_at', value: gateway.token, url: origin, httpOnly: true, sameSite: 'Lax' },
    ]);
    const page = await context.newPage();
    context.setDefaultTimeout(10_000);
    page.setDefaultNavigationTimeout(10_000);
    const main = page.getByRole('main');
    const generation = main.getByRole('region', { name: '매출 리포트 생성', exact: true });
    const trafficFor = (method, path) =>
      gateway.traffic.filter((call) => call === `${method} ${path}`);

    try {
      const [stream, initialReports, document] = await Promise.all([
        apiResponse(page, API.stream),
        apiResponse(page, API.reports),
        page.goto(origin + '/reports/sales', { waitUntil: 'domcontentloaded' }),
      ]);
      assert.equal(document.status(), 200);
      assert.equal(stream.status(), 200);
      assert.match(stream.headers()['content-type'], /^text\/event-stream\b/);
      assert.deepEqual((await envelope(initialReports)).contents, []);
      assert.doesNotMatch(await page.evaluate(() => document.cookie), /cf_admin_at/);

      await generation.getByRole('combobox', { name: /^생성 기간/ }).selectOption('WEEKLY');
      await generation.getByLabel('기준 날짜 (선택)', { exact: true }).fill(SELECTED_DATE);
      const [registration] = await Promise.all([
        apiResponse(page, API.register, 'POST'),
        generation.getByRole('button', { name: '생성 요청', exact: true }).click(),
      ]);
      const headers = await registration.request().allHeaders();
      assert.equal(headers.origin, origin);
      assert.equal(headers[OPERATOR_HEADER], OPERATOR_ID);
      assert.equal(headers.authorization, undefined);
      assert.ok(headers['idempotency-key']);
      assert.equal(headers['idempotency-key'], gateway.registrationKey());

      const receipt = await envelope(registration, 202);
      assert.deepEqual(receipt, RECEIPT);
      assert.notEqual(receipt.jobId, SALES_REPORT_ID);
      const acceptedPeriod = `${receipt.startDate} ~ ${receipt.endDate}`;
      await generation.getByText('리포트 생성 요청을 접수했습니다.', { exact: true }).waitFor();
      await generation.getByText(`주간 ${acceptedPeriod}`, { exact: true }).waitFor();
      const receiptLink = generation.getByRole('link', { name: '작업 상세', exact: true });
      assert.equal(await receiptLink.getAttribute('href'), JOB_HREF);

      const jobListLink = page
        .getByRole('navigation', { name: '어드민 메뉴' })
        .getByRole('link', { name: '백그라운드 작업', exact: true });
      const [jobs] = await Promise.all([apiResponse(page, API.jobs), jobListLink.click()]);
      await page.waitForURL(origin + '/jobs');
      await main.getByRole('heading', { name: '백그라운드 작업', exact: true }).waitFor();
      assert.equal(await generation.count(), 0);
      const [queued] = (await envelope(jobs)).contents;
      assert.equal(queued.jobId, receipt.jobId);
      assert.equal(queued.status.code, 'QUEUED');
      await main.getByRole('cell', { name: receipt.jobId, exact: true }).waitFor();

      const bell = page.getByRole('button', { name: '알림', exact: true });
      const panel = page.getByRole('region', { name: '알림', exact: true });
      const [empty, zero] = await Promise.all([
        apiResponse(page, API.notices),
        apiResponse(page, API.unread),
        bell.click(),
      ]);
      assert.deepEqual((await envelope(empty)).contents, []);
      assert.equal((await envelope(zero)).count, 0);
      await panel.getByText('알림이 없습니다.', { exact: true }).waitFor();
      assert.deepEqual(trafficFor('GET', API.report), []);
      assert.deepEqual(trafficFor('POST', API.read), []);
      const noticeLists = trafficFor('GET', API.notices).length;

      // Wait until the duplicate SSE frames have been handled, before the count refresh can mask a duplicate badge.
      await Promise.all([
        page.waitForRequest((request) => request.url() === origin + API.unread),
        Promise.resolve().then(() => gateway.finishJob()),
      ]);
      const oneUnread = page.getByRole('button', { name: '알림, 읽지 않은 알림 1건', exact: true });
      await oneUnread.waitFor();
      const notification = panel.getByRole('link', { name: NOTICE_TITLE, exact: true });
      await notification.waitFor();
      assert.equal(await panel.getByRole('listitem').count(), 1);
      assert.equal(await page.getByRole('button', { name: '알림 닫기', exact: true }).count(), 1);
      assert.equal(await notification.getAttribute('href'), JOB_HREF);
      assert.equal(trafficFor('GET', API.notices).length, noticeLists);
      gateway.releaseUnreadCount();

      // The tray's pending polling must finish before observing the job detail page's own GET.
      await page.getByRole('button', { name: '끝난 작업 1', exact: true }).waitFor();
      const beforeJob = trafficFor('GET', API.job).length;
      const [read, job] = await Promise.all([
        apiResponse(page, API.read, 'POST'),
        apiResponse(page, API.job),
        notification.click(),
      ]);
      await page.waitForURL(origin + JOB_HREF);
      await main.getByRole('heading', { name: JOB_NAME, exact: true }).waitFor();
      await main.getByText(receipt.jobId, { exact: true }).waitFor();
      const markedRead = await envelope(read);
      assert.equal(markedRead.notificationId, NOTIFICATION_ID);
      assert.equal(markedRead.title, NOTICE_TITLE);
      assert.equal(markedRead.read, true);
      await bell.waitFor();
      const completed = await envelope(job);
      assert.equal(completed.jobId, receipt.jobId);
      assert.equal(completed.status.code, 'SUCCEEDED');
      await main
        .getByRole('region', { name: '진행', exact: true })
        .getByText('성공', { exact: true })
        .waitFor();
      assert.equal(completed.salesReportId, SALES_REPORT_ID);
      assert.ok(trafficFor('GET', API.job).length > beforeJob);
      assert.deepEqual(trafficFor('GET', API.report), []);

      const storedReport = main.getByRole('link', { name: '저장된 리포트 열기', exact: true });
      assert.equal(await storedReport.getAttribute('href'), REPORT_HREF);
      gateway.allowReportRead();
      const [saved] = await Promise.all([apiResponse(page, API.report), storedReport.click()]);
      await page.waitForURL(origin + REPORT_HREF);
      const report = await envelope(saved);
      assert.equal(report.reportId, completed.salesReportId);
      assert.equal(report.jobId, receipt.jobId);
      assert.deepEqual(report.periodType, receipt.periodType);
      assert.deepEqual([report.startDate, report.endDate], [receipt.startDate, receipt.endDate]);

      await main.getByRole('heading', { name: '매출 리포트 상세', exact: true }).waitFor();
      const period = main.locator('dl > div').filter({
        has: page.getByText('기간 (시작일·종료일 포함)', { exact: true }),
      });
      await period.getByText(acceptedPeriod, { exact: true }).waitFor();
      await main.getByText('주간', { exact: true }).waitFor();
      await main.getByText('요청 생성', { exact: true }).waitFor();
      await main.getByText('저장됨', { exact: true }).waitFor();
      assert.equal(
        await main.getByRole('link', { name: '작업 상세', exact: true }).getAttribute('href'),
        JOB_HREF,
      );

      assert.equal(trafficFor('POST', API.register).length, 1);
      assert.equal(trafficFor('GET', API.stream).length, 1);
      assert.equal(trafficFor('POST', API.read).length, 1);
      assert.equal(trafficFor('GET', API.report).length, 1);
      assert.deepEqual(blocked, [], 'Chromium attempted an unapproved request');
    } catch (error) {
      t.diagnostic(admin.logs());
      t.diagnostic(gateway.traffic.join('\n'));
      if (blocked.length) t.diagnostic(blocked.join('\n'));
      const ui = await main.ariaSnapshot({ timeout: 1_000 }).catch(() => '');
      if (ui) t.diagnostic(ui.slice(0, 2_200));
      throw error;
    }
  },
);

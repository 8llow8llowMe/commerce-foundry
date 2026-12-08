// Chromium regression for #221. Requires Node 24, local Chromium and the frontend workspace install.
// Use a separate worktree or stop the admin dev server in this worktree first.
// From the repository root:
//   driver_dir="$(mktemp -d)"
//   npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.58.2
//   NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//     node --test frontend/apps/admin/src/components/sales-report/SalesReportDetail.browser.mjs

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { readFile } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { resolve } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { REPORT_API, REPORT_IDS, startReportGateway } from './sales-report-browser-gateway.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const adminDir = resolve(import.meta.dirname, '../../..');

const period = '2026-11-16 ~ 2026-11-22';
const previousPeriod = '2026-11-09 ~ 2026-11-15';
const missingDates = ['2026-11-17', '2026-11-18', '2026-11-19', '2026-11-20', '2026-11-21'];
const dailyTable = { name: /^일별 순매출 추이/ };

const expectedCurrencies = {
  KRW: {
    unit: '원',
    metrics: [
      ['결제 금액', '12,000원', 12_000],
      ['환불 금액', '3,000원', 3_000],
      ['순매출', '9,000원', 9_000],
    ],
    shipping: [
      ['국내', 1, ['7,000원', '2,000원', '5,000원'], [7_000, 2_000, 5_000]],
      ['해외', 1, ['5,000원', '1,000원', '4,000원'], [5_000, 1_000, 4_000]],
    ],
    netComparison: ['순매출', '9,000원', '확인 불가', '—', '—'],
    previousNet: [0, 9_000, null],
  },
  USD: {
    unit: '센트',
    metrics: [
      ['결제 금액', '$1.25', 125],
      ['환불 금액', '$1.25', 125],
      ['순매출', '$0.00', 0],
    ],
    shipping: [['해외', 1, ['$1.25', '$1.25', '$0.00'], [125, 125, 0]]],
    netComparison: ['순매출', '$0.00', '$1.25', '-$1.25', '-100%'],
    previousNet: [125, -125, -1],
  },
};

function startAdmin(gatewayOrigin) {
  const child = spawn(
    process.execPath,
    [require.resolve('next/dist/bin/next'), 'dev', '-H', '127.0.0.1', '-p', '0'],
    {
      cwd: adminDir,
      env: {
        ...process.env,
        NODE_ENV: 'development',
        GATEWAY_URL: gatewayOrigin,
        NEXT_TELEMETRY_DISABLED: '1',
        FORCE_COLOR: '0',
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    },
  );
  let logs = '';
  const ready = Promise.withResolvers();
  const closed = new Promise((done) => {
    child.once('close', (code, signal) => {
      done();
      ready.reject(new Error('Next exited (' + (code ?? signal) + ')'));
    });
  });
  child.once('error', ready.reject);
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (chunk) => {
      logs = (logs + chunk).slice(-8_000);
      const origin = logs.match(/Local:\s+(http:\/\/127\.0\.0\.1:\d+)/)?.[1];
      if (origin && /Ready in/.test(logs)) ready.resolve(origin);
    });
  }

  return {
    logs: () => logs,
    async origin() {
      return Promise.race([
        ready.promise,
        delay(45_000, null, { ref: false }).then(() => assert.fail('Next did not become ready')),
      ]);
    },
    async close() {
      child.kill('SIGTERM');
      await Promise.race([closed, delay(5_000, null, { ref: false })]);
      if (child.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      await closed;
    },
  };
}

function currencySection(page, currency) {
  return page.getByRole('region', { name: currency + ' 매출' });
}

async function detail(scope, label) {
  return scope
    .getByRole('term')
    .filter({ hasText: new RegExp('^' + label + '$') })
    .locator('xpath=following-sibling::dd')
    .textContent();
}

async function expectStoredBreakdown(page, version) {
  for (const [label, value] of [
    ['기간 유형', '주간'],
    ['기간 \\(시작일·종료일 포함\\)', period],
    ['직전 기간 \\(시작일·종료일 포함\\)', previousPeriod],
    ['정의 버전', version],
    ['매장 시간대', 'Asia/Seoul'],
    ['매출 기록이 없는 날짜', missingDates.join(', ')],
    ['직전 기간의 기록 없는 날짜', '6일'],
  ]) {
    assert.equal((await detail(page, label)).trim(), value, label);
  }

  for (const [currency, expected] of Object.entries(expectedCurrencies)) {
    const section = currencySection(page, currency);
    for (const [label, display] of expected.metrics) {
      assert.equal(await detail(section, label), display, currency + ' ' + label);
    }
    const comparison = section.getByRole('table', { name: /^직전 기간 대비/ });
    const headers = await comparison.getByRole('columnheader').allTextContents();
    assert.deepEqual(headers, [
      '지표',
      '이번 기간 (' + period + ')',
      '직전 기간 (' + previousPeriod + ')',
      '차이',
      '증감률',
    ]);
    const netSale = comparison.getByRole('row').filter({
      has: page.getByRole('rowheader', { name: '순매출', exact: true }),
    });
    assert.deepEqual(await netSale.locator('th, td').allTextContents(), expected.netComparison);
    if (currency === 'KRW') {
      assert.match(
        await comparison.locator('caption').textContent(),
        /직전 기간 해당 통화의 관측 여부 확인 불가/,
      );
      assert.equal(
        await netSale.getByRole('cell', { name: '확인 불가' }).locator('[aria-hidden]').count(),
        0,
      );
    } else {
      assert.match(await comparison.locator('caption').textContent(), /직전 기간 부분 관측/);
    }

    const table = section.getByRole('table', { name: '배송 범위별 매출' });
    assert.deepEqual(await table.getByRole('columnheader').allTextContents(), [
      '배송 범위',
      '주문 수',
      '결제 금액',
      '환불 금액',
      '순매출',
    ]);
    const rows = await table.locator('tbody tr').all();
    assert.deepEqual(
      await Promise.all(rows.map((row) => row.locator('th, td').allTextContents())),
      expected.shipping.map(([scope, orders, displays]) => [scope, String(orders), ...displays]),
    );
  }
}

async function expectDailyTrend(page, version) {
  const legacy = page.getByText('이 리포트에는 일별 순매출이 저장되지 않았습니다.', {
    exact: true,
  });
  if (version === 'v1') {
    assert.equal(await legacy.count(), 1);
    assert.equal(await page.getByRole('table', dailyTable).count(), 0);
    return;
  }

  assert.equal(await legacy.count(), 0);
  for (const [currency, firstDay, lastDay, observedDays] of [
    ['KRW', '4,000원', '5,000원', 2],
    ['USD', '$0.00', '기록 없음', 1],
  ]) {
    const table = currencySection(page, currency).getByRole('table', dailyTable);
    assert.match(
      await table.locator('caption').textContent(),
      new RegExp(currency + ' · 부분 관측 · 7일 중 ' + observedDays + '일 기록'),
    );
    assert.deepEqual(await table.getByRole('rowheader').allTextContents(), [
      '2026-11-16',
      ...missingDates,
      '2026-11-22',
    ]);
    const cells = table.getByRole('cell');
    assert.deepEqual(await cells.allTextContents(), [
      firstDay,
      ...missingDates.map(() => '기록 없음'),
      lastDay,
    ]);

    // A saved zero still has the zero axis. A missing value has no chart track.
    assert.equal(await cells.first().locator('[aria-hidden="true"]').count(), 1);
    assert.equal(await cells.nth(1).locator('[aria-hidden="true"]').count(), 0);
    if (currency === 'USD') {
      assert.equal(await cells.first().locator('[aria-hidden="true"] > span').count(), 1);
      assert.equal(await cells.last().locator('[aria-hidden="true"]').count(), 0);
    } else {
      const firstBar = cells.first().locator('[aria-hidden="true"] > span');
      const lastBar = cells.last().locator('[aria-hidden="true"] > span');
      assert.equal(await firstBar.count(), 2);
      assert.equal(await lastBar.count(), 2);
      const smaller = await firstBar.first().boundingBox();
      const larger = await lastBar.first().boundingBox();
      assert.ok(smaller && larger && smaller.width > 0 && larger.width > smaller.width);
    }
  }
}

function expectCsv(bytes, version) {
  assert.deepEqual(bytes.subarray(0, 3), Buffer.from([0xef, 0xbb, 0xbf]));
  const csv = new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  const lines = csv.split('\r\n');
  assert.equal(lines.shift(), '"구분","통화","항목","지표","값","단위"');
  assert.equal(lines.pop(), '');
  assert.doesNotMatch(lines.join(''), /[\r\n]/);
  const row = (group, currency, item, label, value, unit = '') => {
    const prefix = [
      '"' + group + '"',
      '"' + currency + '"',
      '"' + item + '"',
      '"' + label + '"',
      '',
    ].join(',');
    assert.deepEqual(
      lines.filter((line) => line.startsWith(prefix)),
      [prefix + (value ?? '') + ',"' + unit + '"'],
    );
  };

  for (const [label, value, unit] of [
    ['기간 유형', '"주간"'],
    ['시작일', '"2026-11-16"'],
    ['종료일', '"2026-11-22"'],
    ['직전 시작일', '"2026-11-09"'],
    ['직전 종료일', '"2026-11-15"'],
    ['매장 시간대', '"Asia/Seoul"'],
    ['정의 버전', '"' + version + '"'],
    ['기록 없는 날짜', '"' + missingDates.join(', ') + '"'],
    ['직전 기간 기록 없는 날짜 수', 6, '일'],
  ]) {
    row('기본 정보', '', '', label, value, unit);
  }
  for (const [currency, { unit, metrics, previousNet, shipping }] of Object.entries(
    expectedCurrencies,
  )) {
    for (const [label, , amount] of metrics) {
      row('이번 기간 합계', currency, '', label, amount, unit);
    }
    for (const [scope, orders, , amounts] of shipping) {
      row('배송 범위별 매출', currency, scope, '주문 수', orders, '건');
      for (const [index, [label]] of metrics.entries()) {
        row('배송 범위별 매출', currency, scope, label, amounts[index], unit);
      }
    }
    const [previous, difference, rate] = previousNet;
    row('직전 기간 대비', currency, '순매출', '직전 기간 값', previous, unit);
    row('직전 기간 대비', currency, '순매출', '차이', difference, unit);
    row('직전 기간 대비', currency, '순매출', '증감률', rate, '비율');
  }
  assert.equal(lines.filter((line) => line.startsWith('"배송 범위별 매출",')).length, 12);
  assert.doesNotMatch(csv, /일별 순매출/);

  // Compare both complete downloads with only the definition version field normalized.
  return Buffer.from('\uFEFF' + csv.replace('"정의 버전","' + version + '",', '"정의 버전","",'));
}

test(
  '#221 reads one stored weekly breakdown consistently on screen and in the Chromium download',
  {
    timeout: 120_000,
  },
  async (t) => {
    const gateway = await startReportGateway();
    const admin = startAdmin(gateway.origin);
    let browser;
    const unexpectedRequests = [];
    t.after(async () => {
      try {
        await browser?.close();
      } finally {
        try {
          await admin.close();
        } finally {
          await gateway.close();
        }
      }
    });
    try {
      const origin = await admin.origin();
      browser = await chromium.launch({
        executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
        args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
      });
      const context = await browser.newContext({
        serviceWorkers: 'block',
        acceptDownloads: true,
        reducedMotion: 'reduce',
      });
      const browserReportReads = [];
      const isAdminRead = (request) =>
        new URL(request.url()).origin === origin && ['GET', 'HEAD'].includes(request.method());
      await context.route(/^https?:\/\//, (route) =>
        isAdminRead(route.request()) ? route.continue() : route.abort(),
      );
      context.on('request', (request) => {
        const url = new URL(request.url());
        if (!isAdminRead(request)) {
          unexpectedRequests.push(request.method() + ' ' + url.origin + url.pathname);
        }
        if (url.pathname.startsWith(REPORT_API)) browserReportReads.push(url.pathname);
      });
      await context.addCookies([
        { name: 'cf_admin_at', value: gateway.token, url: origin, httpOnly: true, sameSite: 'Lax' },
      ]);

      try {
        const exports = [];
        const page = await context.newPage();
        for (const [version, reportId] of Object.entries(REPORT_IDS)) {
          const expectedPath = REPORT_API + '/' + reportId;
          const start = gateway.reportReads.length;
          const reportResponse = page.waitForResponse(
            (response) =>
              response.url() === origin + expectedPath && response.request().method() === 'GET',
          );
          void reportResponse.catch(() => {});
          const documentUrl = origin + '/reports/sales/' + reportId;
          const documentResponse = await page.goto(documentUrl, { waitUntil: 'domcontentloaded' });
          assert.equal(documentResponse?.status(), 200);
          assert.equal(page.url(), documentUrl);
          const report = await reportResponse;
          assert.equal(report.status(), 200);
          assert.equal((await report.request().allHeaders()).authorization, undefined);
          assert.doesNotMatch(await page.evaluate(() => document.cookie), /cf_admin_at/);
          await page.getByRole('heading', { name: '매출 리포트 상세' }).waitFor();
          const downloadButton = page.getByRole('button', { name: '매출 리포트 CSV 받기' });
          await downloadButton.waitFor();
          const guide = page.locator('summary').filter({ hasText: '매출 리포트 조회 가이드' });
          const guideContents = guide.locator('..');
          assert.equal(await guideContents.getAttribute('open'), null);
          await guide.press('Enter');
          await guideContents.getByText(/KRW는 원, USD는 센트/).waitFor();
          const startGuide = guideContents.getByRole('button', { name: '단계별 안내 시작' });
          await startGuide.click({ trial: true });
          await startGuide.press('Enter');
          const popover = page.locator('.driver-popover');
          await popover.getByText('보고 기간 확인하기', { exact: true }).waitFor();
          assert.equal(
            await page.locator('.driver-active-element').getAttribute('data-tour'),
            'sales-guide-metadata',
          );
          await popover.getByRole('button', { name: '다음', exact: true }).press('Enter');
          await popover.getByText('통화별 매출과 직전 기간 비교', { exact: true }).waitFor();
          await popover.getByRole('button', { name: '다음', exact: true }).press('Enter');
          await popover.getByText('CSV 받기', { exact: true }).waitFor();
          assert.equal(
            await page.locator('.driver-active-element').getAttribute('data-tour'),
            'sales-guide-csv',
          );
          await popover.getByRole('button', { name: '마치기', exact: true }).press('Enter');
          await popover.waitFor({ state: 'detached' });
          assert.equal(
            await startGuide.evaluate((element) => document.activeElement === element),
            true,
          );
          await guide.press('Enter');
          assert.equal(await guideContents.getAttribute('open'), null);

          await expectStoredBreakdown(page, version);
          await expectDailyTrend(page, version);

          const reads = gateway.reportReads.slice(start);
          assert.ok(reads.length > 0 && reads.every((path) => path === expectedPath));
          const beforeDownload = [gateway.reportReads.length, browserReportReads.length];
          const [download] = await Promise.all([
            page.waitForEvent('download'),
            downloadButton.click(),
          ]);
          assert.equal(
            download.suggestedFilename(),
            'sales-report-2026-11-16-2026-11-22-' + reportId + '.csv',
          );
          exports.push(expectCsv(await readFile(await download.path()), version));
          assert.deepEqual([gateway.reportReads.length, browserReportReads.length], beforeDownload);
        }
        assert.deepEqual(
          exports[0],
          exports[1],
          'The common stored snapshot must export the same CSV',
        );
      } finally {
        await context.close();
      }
      assert.deepEqual(unexpectedRequests, [], 'The browser must only read the local admin origin');
    } catch (error) {
      if (unexpectedRequests.length > 0) {
        t.diagnostic('Unexpected browser requests: ' + unexpectedRequests.join(', '));
      }
      t.diagnostic(admin.logs());
      throw error;
    }
  },
);

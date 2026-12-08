// Chromium regression for #227. Requires Node 24, local Chromium and the frontend workspace install.
// Use a separate worktree or stop the admin dev server in this worktree first.
// From the repository root:
//   driver_dir="$(mktemp -d)"
//   npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.58.2
//   NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//     node --test frontend/apps/admin/src/components/analytics/VisitAnalytics.browser.mjs

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createRequire } from 'node:module';
import { resolve } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { BREAKDOWNS, startVisitGateway, VISIT_API } from './visit-analytics-browser-gateway.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const nextBin = require.resolve('next/dist/bin/next');
const adminDir = resolve(import.meta.dirname, '../../..');
const reportTimeout = 15_000;
const countryTitle = '국가별 유입';
const countryMapTitle = '국가별 유입 지도';
const countryBarNote = '막대는 미분류를 포함한 국가별 유입 합계 대비 각 항목의 비중을 나타냅니다.';

function deadline(promise, message, timeout = reportTimeout) {
  return Promise.race([
    promise,
    delay(timeout, null, { ref: false }).then(() => assert.fail(message)),
  ]);
}

function startAdmin(gatewayOrigin) {
  const child = spawn(process.execPath, [nextBin, 'dev', '-H', '127.0.0.1', '-p', '0'], {
    cwd: adminDir,
    env: {
      ...process.env,
      NODE_ENV: 'development',
      GATEWAY_URL: gatewayOrigin,
      NEXT_TELEMETRY_DISABLED: '1',
      FORCE_COLOR: '0',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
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
    origin: () => deadline(ready.promise, 'Next did not become ready', 45_000),
    async close() {
      child.kill('SIGTERM');
      await Promise.race([closed, delay(5_000, null, { ref: false })]);
      if (child.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      await closed;
    },
  };
}

function seoulToday() {
  const parts = Object.fromEntries(
    new Intl.DateTimeFormat('en', {
      timeZone: 'Asia/Seoul',
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
    })
      .formatToParts(new Date())
      .map(({ type, value }) => [type, value]),
  );
  return `${parts.year}-${parts.month}-${parts.day}`;
}

function relativePeriod(today, start, end) {
  const day = (offset) =>
    new Date(Date.parse(today + 'T00:00:00Z') + offset * 86_400_000).toISOString().slice(0, 10);
  return { from: day(start), to: day(end) };
}

function periodPath(path, { from, to }) {
  return `${path}?from=${from}&to=${to}`;
}

function browserAnalyticsReads(page) {
  const reads = new Map();
  page.on('request', (request) => {
    const url = new URL(request.url());
    if (url.pathname.startsWith(VISIT_API + '/')) {
      reads.set(request, {
        request,
        path: url.pathname + url.search,
        finished: Promise.withResolvers(),
      });
    }
  });
  page.on('requestfinished', (request) => reads.get(request)?.finished.resolve('finished'));
  page.on('requestfailed', (request) => reads.get(request)?.finished.resolve('failed'));
  return reads;
}

function section(page, name) {
  return page.getByRole('region', { name, exact: true });
}

async function expectPeriod(page, origin, period) {
  await page.waitForURL(origin + periodPath('/analytics', period));
  assert.equal(await page.getByLabel('시작일', { exact: true }).inputValue(), period.from);
  assert.equal(await page.getByLabel('종료일', { exact: true }).inputValue(), period.to);
}

async function selectCustom(page, period) {
  const form = page.getByRole('form', { name: '기간 직접 고르기' });
  await form.getByLabel('시작일', { exact: true }).fill(period.from);
  await form.getByLabel('종료일', { exact: true }).fill(period.to);
  await form.getByRole('button', { name: '조회', exact: true }).click();
}

async function expectMetrics(page, values) {
  const summary = section(page, '방문 요약과 체류 시간');
  await summary.getByRole('term').filter({ hasText: '페이지 조회수' }).waitFor();
  assert.deepEqual(await summary.locator('dd').allTextContents(), values);
}

async function expectRows(page, caption, expected) {
  const table = page.getByRole('table', { name: caption, exact: true });
  await table.waitFor();
  const rows = await table.locator('tbody tr').all();
  assert.deepEqual(
    await Promise.all(rows.map((row) => row.locator('th, td').allTextContents())),
    expected,
    caption,
  );
}

async function expectCountryBars(page, shares) {
  const countries = section(page, countryTitle);
  await countries.getByText(countryBarNote, { exact: true }).waitFor();
  const table = countries.getByRole('table', { name: '국가별 유입 집계', exact: true });
  const tracks = await table.locator('td > [aria-hidden="true"]').evaluateAll((elements) =>
    elements.map((track) => {
      const { left, width, height } = track.getBoundingClientRect();
      const fill = track.firstElementChild.getBoundingClientRect();
      return { left, width, height, fillLeft: fill.left, fillWidth: fill.width };
    }),
  );
  assert.equal(tracks.length, shares.length);
  for (const [index, track] of tracks.entries()) {
    assert.ok(track.width > 0 && track.height > 0, 'Country bar must have a visible track');
    assert.equal(track.width, tracks[0].width, 'All country tracks must share one scale');
    assert.equal(track.left, tracks[0].left, 'All country tracks must share one starting edge');
    assert.equal(track.fillLeft, track.left, 'Country bar must start at the track edge');
    assert.ok(
      Math.abs(track.fillWidth - track.width * shares[index]) < 1,
      'Country bar width must use the country subtotal',
    );
  }
  assert.ok(
    await table.evaluate(
      ({ parentElement }) => parentElement.scrollWidth === parentElement.clientWidth,
    ),
    'Country table must fit without horizontal scrolling',
  );
}

async function expectCountryMap(page, expected) {
  const map = page.getByRole('figure', { name: countryMapTitle, exact: true });
  await map.waitFor();
  const svg = map.locator('svg');
  assert.equal(await svg.getAttribute('aria-hidden'), 'true');
  assert.equal(await map.locator('a, button, [tabindex]').count(), 0);
  const shades = [];
  for (const [code, band] of Object.entries(expected)) {
    const path = svg.locator(`[data-country-code="${code}"]`);
    assert.equal(await path.getAttribute('data-band'), band);
    shades.push(await path.evaluate((element) => getComputedStyle(element).fill));
  }
  assert.equal(new Set(shades).size, shades.length, 'Map bands must remain visibly distinct');
  const geometry = await svg.evaluate((element) => {
    const bounds = element.getBBox();
    const { width, height } = element.viewBox.baseVal;
    const layout = element.getBoundingClientRect();
    const figure = element.closest('figure');
    const viewport = document.documentElement;
    return {
      projectedWidth: bounds.width / width,
      projectedHeight: bounds.height / height,
      displayedWidth: layout.width,
      left: layout.left,
      right: layout.right,
      viewportWidth: viewport.clientWidth,
      viewportScrollWidth: viewport.scrollWidth,
      figureWidth: figure.clientWidth,
      figureScrollWidth: figure.scrollWidth,
    };
  });
  assert.ok(geometry.projectedWidth > 0.98 && geometry.projectedHeight > 0.9);
  assert.ok(geometry.displayedWidth > 0);
  assert.ok(geometry.left >= 0 && geometry.right <= geometry.viewportWidth + 1);
  assert.ok(geometry.figureScrollWidth <= geometry.figureWidth + 1);
  assert.ok(geometry.viewportScrollWidth <= geometry.viewportWidth + 1);
  return map;
}

async function expectLatest(page, origin, period) {
  await expectPeriod(page, origin, period);
  await expectMetrics(page, ['345', '34', '24초']);
  await expectRows(page, '페이지별 방문 분석', [['메인', '345', '34', '24초']]);
  await expectRows(page, '유입 경로 집계', [['search.example.kr', '34']]);
  await expectRows(page, 'UTM 유입 집계', [['newsletter', 'email', 'winter-sale', '29']]);
  await expectRows(page, '국가별 유입 집계', [
    ['KR', '13'],
    ['AU', '5'],
    ['VA', '2'],
    ['미분류', '10'],
  ]);
  assert.deepEqual(await section(page, countryTitle).locator('dd').allTextContents(), ['30']);
  await expectCountryBars(page, [13 / 30, 5 / 30, 2 / 30, 10 / 30]);
  const map = await expectCountryMap(page, { KR: 'high', AU: 'middle', JP: 'none' });
  assert.equal(await map.locator('[data-country-code="VA"]').count(), 0);
  await map.getByText('미분류 10건은 국가 경계에 표시할 수 없습니다.', { exact: true }).waitFor();
  await map.getByText('지도에 경계가 없는 국가 코드 VA · 2건', { exact: true }).waitFor();
}

test(
  'Chromium keeps the visit report on its selected period through real BFF reads',
  {
    timeout: 120_000,
  },
  async (t) => {
    const today = seoulToday();
    const initial = relativePeriod(today, -18, -16);
    const latest = relativePeriod(today, -11, -9);
    const retry = relativePeriod(today, -24, -22);
    const empty = relativePeriod(today, -29, -27);
    const denied = relativePeriod(today, -35, -33);
    const countryEmpty = relativePeriod(today, -38, -36);
    const countryDenied = relativePeriod(today, -41, -39);
    const gateway = await startVisitGateway();
    const admin = startAdmin(gateway.origin);
    let browser;
    t.after(async () => {
      gateway.releaseHeld();
      gateway.releaseRetry('referrers');
      gateway.releaseRetry('countries');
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
    const fixturePeriods = { initial, latest, retry, empty, denied, countryEmpty, countryDenied };
    for (const [scenario, period] of Object.entries(fixturePeriods)) {
      gateway.register(scenario, period);
    }

    const unexpectedRequests = [];
    try {
      const origin = await admin.origin();
      browser = await chromium.launch({
        executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
        args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
      });
      const context = await browser.newContext({
        serviceWorkers: 'block',
        timezoneId: 'America/Los_Angeles',
        reducedMotion: 'reduce',
      });
      context.setDefaultTimeout(reportTimeout);
      await context.route(/^https?:\/\//, (route) => {
        const request = route.request();
        const url = new URL(request.url());
        if (url.origin === origin && ['GET', 'HEAD'].includes(request.method()))
          return route.continue();
        unexpectedRequests.push(request.method() + ' ' + url.origin + url.pathname);
        return route.abort();
      });
      await context.addCookies([
        { name: 'cf_admin_at', value: gateway.token, url: origin, httpOnly: true, sameSite: 'Lax' },
      ]);
      const page = await context.newPage();
      const onboarding = Promise.withResolvers();
      t.after(() => onboarding.resolve());
      await context.route('**/api/v1/admin/onboarding/me', async (route) => {
        await onboarding.promise;
        await route.fulfill({
          status: 503,
          json: { dataHeader: { success: false }, dataBody: null },
        });
      });
      const browserReads = browserAnalyticsReads(page);
      const readsFor = (endpoint, period) => {
        const path = periodPath(`${VISIT_API}/${endpoint}`, period);
        return [...browserReads.values()].filter((read) => read.path === path);
      };

      const documentResponse = await page.goto(origin + periodPath('/analytics', initial));
      assert.equal(documentResponse?.status(), 200);
      await page.getByRole('heading', { name: '방문 분석', exact: true }).waitFor();
      await expectPeriod(page, origin, initial);
      await expectMetrics(page, ['1,200', '87', '0초']);
      const guide = page.locator('summary').filter({ hasText: '방문 분석 조회 가이드' });
      const guideContents = guide.locator('..');
      assert.equal(await guideContents.getAttribute('open'), null);
      await guide.press('Enter');
      await guideContents.getByText(/동의한 고객의 활동을 집계합니다/).waitFor();
      const startGuide = guideContents.getByRole('button', { name: '단계별 안내 시작' });
      const popover = page.locator('.driver-popover');
      assert.equal(await startGuide.isDisabled(), true);
      assert.equal(await popover.count(), 0);
      onboarding.resolve();
      await startGuide.click({ trial: true });
      await startGuide.press('Enter');
      await popover.getByText('기간 고르기', { exact: true }).waitFor();
      assert.equal(
        await page.locator('.driver-active-element').getAttribute('data-tour'),
        'analytics-guide-period',
      );
      await popover.getByRole('button', { name: '다음', exact: true }).press('Enter');
      await popover.getByText('방문 요약과 체류 시간', { exact: true }).waitFor();
      assert.equal(
        await page.locator('.driver-active-element').getAttribute('data-tour'),
        'analytics-guide-summary',
      );
      await page.keyboard.press('Escape');
      await popover.waitFor({ state: 'detached' });
      assert.equal(
        await startGuide.evaluate((element) => document.activeElement === element),
        true,
      );
      await guide.press('Enter');
      assert.equal(await guideContents.getAttribute('open'), null);
      await expectRows(page, '페이지별 방문 분석', [
        ['상품 상세', '700', '61', '—'],
        ['메인', '500', '26', '0초'],
      ]);
      await expectRows(page, '유입 경로 집계', [
        ['search.example.kr', '61'],
        ['직접 유입', '20'],
        ['기타', '6'],
      ]);
      await expectRows(page, 'UTM 유입 집계', [['newsletter', '—', 'winter-sale', '12']]);
      const initialSummary = await readsFor('summary', initial).at(-1)?.request.response();
      assert.equal(initialSummary?.status(), 200);
      assert.equal((await initialSummary.request().allHeaders()).authorization, undefined);
      assert.doesNotMatch(await page.evaluate(() => document.cookie), /cf_admin_at/);
      const countries = section(page, countryTitle);
      await countries
        .getByRole('status')
        .getByText('국가별 유입 집계를 사용할 수 없습니다.', { exact: true })
        .waitFor();
      assert.equal(await countries.locator('figure, table, dd, button').count(), 0);
      assert.equal(await countries.getByText(countryBarNote, { exact: true }).count(), 0);
      const missingCountries = await readsFor('countries', initial).at(-1)?.request.response();
      assert.equal(missingCountries?.status(), 404);
      assert.equal((await missingCountries.json()).dataHeader.resultCode, 'COMMON_001');
      assert.match((await missingCountries.headerValue('cache-control')) ?? '', /\bno-store\b/);

      // The quick preset is based on the current document's server-supplied KST day.
      const serverToday = await page.getByLabel('종료일', { exact: true }).getAttribute('max');
      assert.ok([today, seoulToday()].includes(serverToday), 'Date input must use the KST day');
      const held = relativePeriod(serverToday, -6, 0);
      gateway.register('held', held);
      const quick = page.getByRole('button', { name: '최근 7일', exact: true });
      await quick.click();
      await expectPeriod(page, origin, held);
      assert.equal(await quick.getAttribute('aria-pressed'), 'true');
      await deadline(gateway.heldArrived, 'All older breakdown reads must reach the gateway');
      for (const name of ['방문 요약과 체류 시간', '유입 경로', 'UTM 유입', countryTitle]) {
        const region = section(page, name);
        await region.getByRole('status').getByText('불러오는 중…', { exact: true }).waitFor();
        assert.equal(await region.getByRole('term').count(), 0);
        assert.equal(await region.getByRole('table').count(), 0);
      }
      const oldGatewayReads = gateway.reads.filter(
        (read) => read.scenario === 'held' && BREAKDOWNS.includes(read.section),
      );
      const oldBrowserReads = BREAKDOWNS.flatMap((endpoint) => {
        const reads = readsFor(endpoint, held);
        assert.ok(reads.length > 0, 'Missing older browser read for ' + endpoint);
        return reads;
      });

      await selectCustom(page, latest);
      await expectLatest(page, origin, latest);
      assert.ok(
        oldGatewayReads.every((read) => read.sent === null),
        'Older responses must still be held',
      );
      gateway.releaseHeld();
      const upstream = await deadline(
        Promise.all(oldGatewayReads.map((read) => read.finished)),
        'Older gateway responses must finish or close',
      );
      const sentSections = new Set(
        oldGatewayReads.filter(({ sent }) => sent === 200).map(({ section }) => section),
      );
      assert.deepEqual(sentSections, new Set(BREAKDOWNS), 'Each held section must send a late 200');
      let aborted = 0;
      for (const read of oldBrowserReads) {
        const terminal = await deadline(
          read.finished.promise,
          'Older browser read must settle: ' + read.path,
        );
        if (terminal === 'failed') {
          assert.equal(read.request.failure()?.errorText, 'net::ERR_ABORTED', read.path);
          aborted += 1;
        } else {
          assert.equal((await read.request.response())?.status(), 200, read.path);
        }
      }
      // Let Chromium process work queued by any completed fetch before checking the same view again.
      await page.evaluate(
        () => new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(done))),
      );
      await expectLatest(page, origin, latest);
      assert.doesNotMatch(await page.getByRole('main').innerText(), /812|52초|summer-sale|\bJP\b/);
      const desktop = page.viewportSize();
      await page.setViewportSize({ width: 390, height: 844 });
      await expectCountryBars(page, [13 / 30, 5 / 30, 2 / 30, 10 / 30]);
      await expectCountryMap(page, { KR: 'high', AU: 'middle', JP: 'none' });
      await page.setViewportSize(desktop);
      t.diagnostic(
        `Older gateway reads settled with ${upstream.join(', ')}. Chromium aborted ${aborted} of ${oldBrowserReads.length}.`,
      );

      await selectCustom(page, retry);
      await expectPeriod(page, origin, retry);
      const retryCases = [
        ['referrers', '유입 경로', '유입 경로 집계', [['search.example.kr', '56']]],
        ['countries', countryTitle, '국가별 유입 집계', [['US', '42']]],
      ];
      for (const [endpoint, title] of retryCases) {
        await section(page, title)
          .getByRole('alert')
          .getByText('불러오지 못했습니다. 잠시 후 다시 시도해 주세요.')
          .waitFor();
        const failed = await readsFor(endpoint, retry).at(-1)?.request.response();
        assert.equal(failed?.status(), 503);
        if (endpoint === 'countries') {
          assert.equal((await failed.json()).dataHeader.resultCode, 'VISIT_ANALYTICS_004');
          assert.equal(await countries.locator('figure, table, dd').count(), 0);
          assert.equal(await countries.getByText(countryBarNote, { exact: true }).count(), 0);
        }
      }
      await expectMetrics(page, ['567', '56', '16초']);
      await expectRows(page, 'UTM 유입 집계', [['newsletter', 'email', 'winter-sale', '39']]);
      await page.getByText('이 기간에 집계된 상품 조회가 없습니다.', { exact: true }).waitFor();

      for (const [endpoint, title, caption, rows] of retryCases) {
        const region = section(page, title);
        const beforeRetry = { gateway: gateway.reads.length, browser: browserReads.size };
        await region.getByRole('button', { name: title + ' 다시 불러오기' }).click();
        await deadline(gateway.retryArrived(endpoint), endpoint + ' retry must reach the gateway');
        await region.getByRole('status').getByText('불러오는 중…', { exact: true }).waitFor();
        await expectPeriod(page, origin, retry);
        await expectMetrics(page, ['567', '56', '16초']);
        await expectRows(page, 'UTM 유입 집계', [['newsletter', 'email', 'winter-sale', '39']]);
        gateway.releaseRetry(endpoint);
        await expectRows(page, caption, rows);
        await expectPeriod(page, origin, retry);
        await expectMetrics(page, ['567', '56', '16초']);
        await expectRows(page, 'UTM 유입 집계', [['newsletter', 'email', 'winter-sale', '39']]);
        const retryPath = periodPath(VISIT_API + '/' + endpoint, retry);
        assert.deepEqual(
          gateway.reads.slice(beforeRetry.gateway).map((read) => [read.path, read.sent]),
          [[retryPath, 200]],
        );
        assert.deepEqual(
          [...browserReads.values()].slice(beforeRetry.browser).map((read) => read.path),
          [retryPath],
        );
        assert.deepEqual(
          gateway.reads.filter((read) => read.path === retryPath).map((read) => read.sent),
          [503, 200],
        );
      }
      assert.deepEqual(await countries.locator('dd').allTextContents(), ['42']);
      await expectCountryBars(page, [1]);
      await expectCountryMap(page, { US: 'high', KR: 'none' });
      await expectRows(page, '유입 경로 집계', [['search.example.kr', '56']]);

      await selectCustom(page, empty);
      await expectPeriod(page, origin, empty);
      await expectMetrics(page, ['0', '0', '—']);
      for (const [name, message] of [
        ['방문 요약과 체류 시간', '이 기간에 집계된 페이지 조회가 없습니다.'],
        ['유입 경로', '이 기간에 집계된 유입 경로가 없습니다.'],
        ['UTM 유입', '이 기간에 집계된 UTM 유입이 없습니다.'],
        [countryTitle, '이 기간에 집계된 국가별 유입이 없습니다.'],
      ]) {
        const region = section(page, name);
        await region.getByRole('status').getByText(message, { exact: true }).waitFor();
        assert.equal(await region.getByRole('table').count(), 0);
      }

      assert.equal(await countries.locator('figure, dd, button').count(), 0);
      assert.equal(await countries.getByText(countryBarNote, { exact: true }).count(), 0);

      await selectCustom(page, countryEmpty);
      await expectPeriod(page, origin, countryEmpty);
      await expectMetrics(page, ['220', '33', '—']);
      await countries
        .getByRole('status')
        .getByText('이 기간에 집계된 국가별 유입이 없습니다.', { exact: true })
        .waitFor();
      const emptyCountries = await readsFor('countries', countryEmpty).at(-1)?.request.response();
      assert.equal(emptyCountries?.status(), 200);
      assert.deepEqual((await emptyCountries.json()).dataBody, { totalVisits: 0, rows: [] });
      assert.match((await emptyCountries.headerValue('cache-control')) ?? '', /\bno-store\b/);
      assert.equal(await countries.locator('figure, table, dd, button').count(), 0);

      async function expectReportDenied(endpoint, period) {
        const deniedUrl = origin + periodPath('/analytics', period);
        await page.waitForURL(deniedUrl);
        await page
          .getByRole('status')
          .getByText('이 기능을 사용할 권한이 없습니다.', { exact: true })
          .waitFor();
        const forbidden = await readsFor(endpoint, period).at(-1)?.request.response();
        assert.equal(forbidden?.status(), 403);
        assert.equal((await forbidden.json()).dataHeader.resultCode, 'SECURITY_005');
        assert.match((await forbidden.headerValue('cache-control')) ?? '', /\bno-store\b/);
        assert.equal(page.url(), deniedUrl);
        assert.equal(await section(page, '기간').count(), 0);
        assert.equal(await section(page, '방문 요약과 체류 시간').count(), 0);
        assert.equal(await section(page, '유입 경로').count(), 0);
        assert.equal(await section(page, 'UTM 유입').count(), 0);
        assert.equal(await countries.count(), 0);
      }

      await selectCustom(page, countryDenied);
      await expectReportDenied('countries', countryDenied);
      const deniedDocument = await page.goto(origin + periodPath('/analytics', denied));
      assert.equal(deniedDocument?.status(), 200);
      await expectReportDenied('summary', denied);

      const allowedAnalytics = new Set(
        [...Object.values(fixturePeriods), held].flatMap((period) =>
          ['products/top', ...BREAKDOWNS].map((endpoint) =>
            periodPath(VISIT_API + '/' + endpoint, period),
          ),
        ),
      );
      for (const read of browserReads.values()) {
        assert.equal(read.request.method(), 'GET');
        assert.ok(
          allowedAnalytics.has(read.path),
          'Unexpected browser analytics read: ' + read.path,
        );
      }
      assert.deepEqual(unexpectedRequests, [], 'Chromium must only read the local admin origin');
    } catch (error) {
      if (unexpectedRequests.length)
        t.diagnostic('Unexpected browser reads: ' + unexpectedRequests.join(', '));
      t.diagnostic(admin.logs());
      t.diagnostic(
        'Gateway analytics reads: ' +
          JSON.stringify(gateway.reads.map(({ path, sent }) => [path, sent])),
      );
      throw error;
    }
  },
);

test(
  'Chromium verifies product view ranking periods, empty data, retry and access',
  { timeout: 120_000 },
  async (t) => {
    const gateway = await startVisitGateway();
    const admin = startAdmin(gateway.origin);
    let browser;
    t.after(async () => {
      gateway.releaseHeld();
      gateway.releaseRetry('products/top');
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

    const today = seoulToday();
    // Allow the server to cross KST midnight while Next starts.
    for (const day of [today, relativePeriod(today, 1, 1).to]) {
      gateway.register('ranking-month', { from: day.slice(0, 8) + '01', to: day });
    }
    const periods = {
      held: relativePeriod(today, -52, -50),
      latest: relativePeriod(today, -45, -42),
      empty: relativePeriod(today, -39, -37),
      retry: relativePeriod(today, -32, -30),
      invalid: relativePeriod(today, -24, -22),
      denied: relativePeriod(today, -17, -15),
      expired: relativePeriod(today, -10, -8),
    };
    for (const [scenario, period] of Object.entries(periods)) {
      gateway.register('ranking-' + scenario, period);
    }

    const top = VISIT_API + '/products/top';
    const caption = '상품 조회수 순위. 막대를 누르면 그 상품의 일별 추이를 봅니다.';
    const empty = '이 기간에 집계된 상품 조회가 없습니다.';
    const unexpectedRequests = [];
    try {
      const origin = await admin.origin();
      browser = await chromium.launch({
        executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
        args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
      });
      const context = await browser.newContext({
        serviceWorkers: 'block',
        timezoneId: 'America/Los_Angeles',
      });
      context.setDefaultTimeout(reportTimeout);
      await context.route(/^https?:\/\//, (route) => {
        const request = route.request();
        const url = new URL(request.url());
        if (url.origin === origin && ['GET', 'HEAD'].includes(request.method()))
          return route.continue();
        unexpectedRequests.push(request.method() + ' ' + url.origin + url.pathname);
        return route.abort();
      });
      await context.addCookies([
        { name: 'cf_admin_at', value: gateway.token, url: origin, httpOnly: true, sameSite: 'Lax' },
      ]);
      const page = await context.newPage();
      const browserReads = browserAnalyticsReads(page);
      const waitAndApply = async (period, status, code = null) => {
        const path = periodPath(top, period);
        const [response] = await Promise.all([
          page.waitForResponse(
            (response) => response.url() === origin + path && response.status() === status,
          ),
          selectCustom(page, period),
        ]);
        assert.equal((await response.json()).dataHeader.resultCode, code);
        const reads = gateway.reads.filter((read) => read.path === path);
        assert.ok(
          reads.some((read) => read.sent === status),
          path,
        );
      };

      assert.equal((await page.goto(origin + '/analytics'))?.status(), 200);
      const table = page.getByRole('table', { name: caption, exact: true });
      await table.getByRole('link', { name: '합성 상품 다', exact: true }).waitFor();
      await table.getByRole('link', { name: '합성 상품 가', exact: true }).waitFor();
      await table.getByRole('link', { name: '합성 상품 나', exact: true }).waitFor();
      await expectRows(page, caption, [
        ['1', '합성 상품 가', '1,200', ''],
        ['1', '합성 상품 나', '1,200', ''],
        ['3', '합성 상품 다', '24', ''],
      ]);
      const monthEnd = await page.getByLabel('종료일', { exact: true }).getAttribute('max');
      const month = { from: monthEnd.slice(0, 8) + '01', to: monthEnd };
      assert.equal(await page.getByLabel('시작일', { exact: true }).inputValue(), month.from);
      assert.equal(await page.getByLabel('종료일', { exact: true }).inputValue(), month.to);
      assert.equal(page.url(), origin + '/analytics');
      assert.ok(
        gateway.reads.some((read) => read.path === periodPath(top, month) && read.sent === 200),
      );
      const monthlyDailyPath = periodPath(VISIT_API + '/products/9007199254740993/daily', month);
      await page.getByRole('button', { name: '표로 보기' }).waitFor();
      assert.ok(gateway.reads.some((read) => read.path === monthlyDailyPath && read.sent === 200));
      assert.equal(
        await table.getByRole('link', { name: '합성 상품 가', exact: true }).getAttribute('href'),
        '/products/9007199254740993',
      );
      assert.equal(
        await table
          .getByRole('button', { name: '합성 상품 가 일별 추이 보기' })
          .getAttribute('aria-pressed'),
        'true',
      );

      await selectCustom(page, periods.held);
      await expectPeriod(page, origin, periods.held);
      await deadline(gateway.heldArrived, 'Older top-products read must reach the gateway');
      assert.equal(await table.count(), 0);
      const heldReads = gateway.reads.filter(
        ({ scenario, section }) => scenario === 'ranking-held' && section === 'products/top',
      );
      const heldPath = periodPath(top, periods.held);
      const heldBrowserReads = [...browserReads.values()].filter(({ path }) => path === heldPath);
      assert.ok(heldBrowserReads.length > 0);
      await waitAndApply(periods.latest, 200);
      await expectPeriod(page, origin, periods.latest);
      await table.getByRole('link', { name: '합성 최신 상품' }).waitFor();
      assert.ok(heldReads.every(({ sent }) => sent === null));
      gateway.releaseHeld();
      await deadline(
        Promise.all(heldReads.map(({ finished }) => finished)),
        'Older top-products response must settle',
      );
      assert.ok(heldReads.some(({ sent }) => sent === 200));
      for (const { finished } of heldBrowserReads) {
        await deadline(finished.promise, 'Older browser ranking request must settle');
      }
      await page.evaluate(
        () => new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(done))),
      );
      await expectRows(page, caption, [['1', '합성 최신 상품', '230', '']]);

      await waitAndApply(periods.empty, 200);
      await page.getByRole('status').getByText(empty, { exact: true }).waitFor();
      await expectPeriod(page, origin, periods.empty);
      assert.equal(await table.count(), 0);
      assert.ok(
        gateway.reads.every(
          ({ scenario, section }) => scenario !== 'ranking-empty' || !section.endsWith('/daily'),
        ),
      );

      await waitAndApply(periods.retry, 503, 'FIXTURE_UNAVAILABLE');
      const retry = page.getByRole('button', { name: '다시 불러오기', exact: true });
      await retry.waitFor();
      assert.equal(await table.count(), 0);
      assert.equal(await page.getByText(empty, { exact: true }).count(), 0);
      const path = periodPath(top, periods.retry);
      const retryResponse = page.waitForResponse(
        (response) => response.url() === origin + path && response.status() === 200,
      );
      await retry.click();
      await deadline(gateway.retryArrived('products/top'), 'Rank retry must use the same period');
      gateway.releaseRetry('products/top');
      await retryResponse;
      await table.getByRole('link', { name: '합성 최신 상품' }).waitFor();
      await expectRows(page, caption, [['1', '합성 최신 상품', '410', '']]);
      await expectPeriod(page, origin, periods.retry);
      assert.deepEqual(
        gateway.reads.filter((read) => read.path === path).map(({ sent }) => sent),
        [503, 200],
      );

      await waitAndApply(periods.invalid, 400, 'VISIT_ANALYTICS_101');
      await page
        .getByRole('alert')
        .getByText(
          '볼 수 없는 기간입니다. 오늘까지, 최근 400일 안에서 최대 31일로 다시 골라 주세요.',
          { exact: true },
        )
        .waitFor();
      assert.equal(await table.count(), 0);
      assert.equal(await retry.count(), 0);

      await waitAndApply(periods.denied, 403, 'SECURITY_005');
      await page
        .getByRole('status')
        .getByText('이 기능을 사용할 권한이 없습니다.', { exact: true })
        .waitFor();
      assert.equal(page.url(), origin + periodPath('/analytics', periods.denied));
      assert.equal(await section(page, '기간').count(), 0);
      assert.equal(await table.count(), 0);
      assert.equal(await section(page, '방문 요약과 체류 시간').count(), 0);

      const expiredReport = periodPath('/analytics', periods.expired);
      const expiredResponse = page.waitForResponse(
        (response) =>
          response.url() === origin + periodPath(top, periods.expired) && response.status() === 401,
      );
      await page.goto(origin + expiredReport);
      assert.equal((await (await expiredResponse).json()).dataHeader.resultCode, 'SECURITY_001');
      await page.waitForURL(origin + '/login?next=' + encodeURIComponent(expiredReport));
      assert.equal(await table.count(), 0);
      assert.deepEqual(unexpectedRequests, [], 'Chromium must only read the local admin origin');
    } catch (error) {
      t.diagnostic(admin.logs());
      t.diagnostic(JSON.stringify(gateway.reads.map(({ path, sent }) => [path, sent])));
      throw error;
    }
  },
);

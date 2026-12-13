// Build @cf/admin with a loopback GATEWAY_URL before running this regression.
// From the repository root, use Node 24, Chromium and playwright-core on NODE_PATH:
//   NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//     node --test frontend/apps/admin/src/components/settlement/SettlementPayout.browser.mjs

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { createServer as createPortProbe } from 'node:net';
import { tmpdir } from 'node:os';
import { basename, join, resolve } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { DAYS_PATH, MISMATCHES_PATH } from './settlement-browser-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const LOOPBACK = '127.0.0.1';
const ADMIN_DIR = resolve(import.meta.dirname, '../../..');
const RANGE = { from: '2026-11-25', to: '2026-11-29' };
const NEW_RANGE = { from: '2026-11-24', to: '2026-11-24' };
const FOLLOW_UP = '미해결 대사 불일치 보기';
const SUMMARY_ERROR = 'PG 지급 관측 정보를 조회하지 못했습니다.';
const FORBIDDEN = '이 기능을 사용할 권한이 없습니다.';
const CAPTURED_AT = '2026-11-29T16:30:00Z';
const SCHEDULE_DATES = ['2026-12-01', '2026-12-03'];
const NEW_SCHEDULE_DATE = '2026-11-30';
const MIXED_HREF = '/settlements?' + new URLSearchParams(RANGE);
const OPEN_QUERY = { ...RANGE, status: 'OPEN', page: '0' };
const OPEN_HREF = '/settlements?' + new URLSearchParams(OPEN_QUERY) + '#settlement-mismatches';
const money = (amount) => ({ amount, currency: 'KRW' });
const metadata = (code, name) => ({ code, name, description: '' });
const collected = metadata('COLLECTED', '수집 완료');
const failed = metadata('FAILED', '실행 실패');
const schedule = (observedAt, dates, undatedItemCount) => ({
  dates,
  undatedItemCount,
  source: 'TOSS_SETTLEMENT',
  observedAt,
});

const observedDay = {
  soldDate: RANGE.to,
  status: collected,
  pgAmountTotal: money(30_000),
  feeTotal: money(900),
  payOutTotal: money(29_100),
  itemCount: 3,
  mismatchCount: 0,
  collectedAt: CAPTURED_AT,
  reconciledAt: null,
  payoutSchedule: schedule(CAPTURED_AT, SCHEDULE_DATES, 1),
};
const zeroDay = {
  ...observedDay,
  soldDate: RANGE.from,
  pgAmountTotal: money(0),
  feeTotal: money(0),
  payOutTotal: money(0),
  itemCount: 0,
  payoutSchedule: schedule(CAPTURED_AT, [], 0),
};
const mixedDays = [
  observedDay,
  {
    ...observedDay,
    soldDate: '2026-11-28',
    status: failed,
    pgAmountTotal: money(-450),
    feeTotal: money(-30),
    payOutTotal: money(-420),
    itemCount: 1,
    mismatchCount: 2,
    collectedAt: '2026-11-29T01:00:00Z',
    reconciledAt: '2026-11-29T01:10:00Z',
    payoutSchedule: schedule('2026-11-29T01:00:00Z', ['2026-12-02'], 0),
  },
  { ...zeroDay, soldDate: '2026-11-27', status: failed, collectedAt: null, payoutSchedule: null },
  zeroDay,
];
const openMismatch = {
  mismatchId: '101',
  soldDate: '2026-11-28',
  paymentKey: 'fixture2***',
  paymentId: null,
  type: metadata('AMOUNT', '승인 금액 불일치'),
  status: metadata('OPEN', '미해결'),
  expected: money(12_000),
  actual: money(11_500),
  detectedAt: '2026-11-29T01:10:00Z',
  resolvedAt: null,
  resolution: null,
  resolutionNote: null,
};
const resolvedMismatch = {
  ...openMismatch,
  mismatchId: '102',
  paymentKey: 'fixture3***',
  type: metadata('CANCEL_TOTAL', '취소 금액 불일치'),
  status: metadata('RESOLVED', '해결'),
  expected: { amount: 125, currency: 'USD' },
  actual: { amount: -150, currency: 'USD' },
  resolvedAt: '2026-11-29T02:10:00Z',
  resolution: metadata('MANUAL', '직접 확인 후 해소'),
  resolutionNote: '합성 정산 자료 확인',
};

function json(response, status, body) {
  response.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
  response.end(JSON.stringify(body));
}

function ok(response, dataBody) {
  json(response, 200, { dataHeader: { success: true }, dataBody });
}

function failure(response, status) {
  const resultCode = status === 403 ? 'SECURITY_005' : 'SETTLEMENT_501';
  json(response, status, { dataHeader: { success: false, resultCode }, dataBody: null });
}

function mismatchPage(contents, page = 0) {
  const totalElements = page * 20 + contents.length;
  return { contents, page, size: 20, totalElements, totalPages: Math.ceil(totalElements / 20) };
}

async function startGateway(t) {
  const sessions = new Map();
  const unexpected = [];
  const server = createServer((request, response) => {
    void serve(request, response).catch((cause) => {
      unexpected.push(cause.message);
      response.writeHead(500).end();
    });
  });
  server.listen(0, LOOPBACK);
  await once(server, 'listening');
  t.after(async () => {
    const closed = once(server, 'close');
    server.close();
    server.closeAllConnections();
    await closed;
    assert.deepEqual(unexpected, [], 'Unexpected gateway traffic');
  });
  const origin = `http://${LOOPBACK}:${server.address().port}`;

  async function serve(request, response) {
    const url = new URL(request.url, origin);
    assert.equal(request.method, 'GET');
    if (url.pathname === '/actuator/health') return json(response, 200, { status: 'UP' });
    const session = sessions.get(request.headers.authorization);
    assert.ok(session, `Expected synthetic admin authorization for ${url.pathname}`);
    assert.equal(request.headers.cookie, undefined);

    switch (url.pathname) {
      case DAYS_PATH:
      case MISMATCHES_PATH: {
        const params = Object.fromEntries(url.searchParams);
        const isNew = params.from === NEW_RANGE.from && params.to === NEW_RANGE.to;
        assert.deepEqual({ from: params.from, to: params.to }, isNew ? NEW_RANGE : RANGE);
        session.reads.push({ path: url.pathname, params });
        if (isNew) await session.newPeriod?.promise;
        if (url.pathname === DAYS_PATH) {
          await session.daysGate?.promise;
          const status = session.dayStatuses.shift() ?? 200;
          if (status !== 200) return failure(response, status);
          return ok(
            response,
            isNew
              ? [
                  {
                    ...observedDay,
                    soldDate: NEW_RANGE.from,
                    payOutTotal: money(789),
                    payoutSchedule: schedule(CAPTURED_AT, [NEW_SCHEDULE_DATE], 0),
                  },
                ]
              : (session.days ?? mixedDays),
          );
        }
        await session.mismatchesGate?.promise;
        const status = session.mismatchStatuses.shift() ?? 200;
        if (status !== 200) return failure(response, status);
        const rows = isNew
          ? []
          : session.mismatchRows
            ? session.mismatchRows.filter(
                (row) => !params.status || row.status.code === params.status,
              )
            : [params.status === 'RESOLVED' ? resolvedMismatch : openMismatch];
        return ok(response, mismatchPage(rows, Number(params.page)));
      }
      case '/api/v1/admin/onboarding/me':
        return ok(response, {
          tours: [{ guideKey: 'console', guideVersion: 1, status: metadata('COMPLETED', '완료') }],
          tasks: [],
        });
      case '/api/v1/admin/notifications/unread-count':
        return ok(response, { count: 0 });
      case '/api/v1/admin/notifications':
        return ok(response, mismatchPage([]));
      case '/api/v1/admin/notifications/stream':
        response.writeHead(200, {
          'Content-Type': 'text/event-stream',
          'Cache-Control': 'no-store',
        });
        response.write(': fixture\n\n');
        return;
      default:
        assert.fail(`Unexpected fixture request: ${url.pathname}`);
    }
  }

  return {
    origin,
    session(role, options) {
      const claims = Buffer.from(JSON.stringify({ sub: '501', role })).toString('base64url');
      const token = `e30.${claims}.fixture-${sessions.size}`;
      const session = { token, reads: [], dayStatuses: [], mismatchStatuses: [], ...options };
      sessions.set(`Bearer ${token}`, session);
      return session;
    },
  };
}

async function startAdmin(t, gatewayOrigin) {
  const runtime = await mkdtemp(join(tmpdir(), 'cf-settlement-payout-'));
  let child;
  let closed;
  let output = '';
  t.after(async () => {
    try {
      if (child?.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      await closed;
    } finally {
      await rm(runtime, { recursive: true, force: true, maxRetries: 3 });
    }
  });
  const build = join(ADMIN_DIR, '.next');
  const cwd = join(runtime, 'apps/admin');
  await cp(join(build, 'standalone'), runtime, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !basename(source).startsWith('.env'),
  });
  await cp(join(build, 'static'), join(cwd, '.next/static'), { recursive: true });
  await cp(join(ADMIN_DIR, 'public'), join(cwd, 'public'), { recursive: true });

  // The standalone server defaults to port 3000 when given PORT=0.
  const probe = createPortProbe();
  probe.listen(0, LOOPBACK);
  await once(probe, 'listening');
  const { port } = probe.address();
  await new Promise((done) => probe.close(done));

  const ready = Promise.withResolvers();
  child = spawn(process.execPath, ['server.js'], {
    cwd,
    env: {
      HOSTNAME: LOOPBACK,
      PORT: String(port),
      GATEWAY_URL: gatewayOrigin,
      NEXT_TELEMETRY_DISABLED: '1',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  child.once('error', ready.reject);
  closed = new Promise((done) => {
    child.once('close', (code, signal) => {
      done();
      ready.reject(new Error(`Next exited (${code ?? signal})\n${output}`));
    });
  });
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (chunk) => {
      output = (output + chunk).slice(-8_000);
      if (/Ready in/.test(output)) ready.resolve();
    });
  }
  await Promise.race([
    ready.promise,
    delay(30_000, null, { ref: false }).then(() =>
      assert.fail(`Next startup timed out\n${output}`),
    ),
  ]);
  const origin = `http://${LOOPBACK}:${port}`;
  const health = await fetch(`${origin}/api/health`, { signal: AbortSignal.timeout(10_000) });
  assert.equal(health.status, 200);
  assert.deepEqual(await health.json(), { app: 'UP', gateway: 'UP' });
  return origin;
}

const exact = (scope, text) => scope.getByText(text, { exact: true });
const summary = (page) => page.getByRole('region', { name: '일별 정산 요약', exact: true });
const summaryTable = (page) => summary(page).getByRole('table', { name: '일별 정산 요약' });
const mismatchTable = (page) => page.getByRole('table', { name: '대사 불일치 목록' });
const followUp = (page) => summary(page).getByRole('link', { name: FOLLOW_UP, exact: true });
const rowFor = (table, date) =>
  table
    .getByRole('row')
    .filter({ has: table.page().getByRole('rowheader', { name: date, exact: true }) });

async function cellsByRowAndColumn(table) {
  const headers = await table.getByRole('columnheader').allTextContents();
  return (date, label) => {
    const index = headers.indexOf(label);
    assert.notEqual(index, -1, label);
    return rowFor(table, date).locator('th, td').nth(index);
  };
}

function dateTimes(cell) {
  return cell
    .locator('time')
    .evaluateAll((elements) => elements.map((time) => [time.dateTime, time.textContent]));
}

async function visit(page, origin, href = MIXED_HREF) {
  const response = await page.goto(origin + href, { waitUntil: 'domcontentloaded' });
  assert.equal(response?.status(), 200);
}

function waitForRead(page, path, predicate = () => true) {
  return page.waitForResponse((result) => {
    const url = new URL(result.url());
    return url.pathname === path && predicate(url.searchParams);
  });
}

test(
  '#221 PG payout observations in Chromium through the admin BFF',
  { timeout: 120_000 },
  async (t) => {
    const gateway = await startGateway(t);
    const origin = await startAdmin(t, gateway.origin);
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
      args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
    });
    t.after(() => browser.close());

    async function scenario(run, { locale, ...options } = {}, role = 'OWNER') {
      const session = gateway.session(role, options);
      const context = await browser.newContext({
        locale,
        serviceWorkers: 'block',
        timezoneId: 'America/Los_Angeles',
      });
      const requests = [];
      const blocked = [];
      try {
        context.setDefaultTimeout(10_000);
        await context.route(/^https?:\/\//, (route) => {
          const { url, method } = {
            url: new URL(route.request().url()),
            method: route.request().method(),
          };
          requests.push(url);
          if (url.origin === origin && ['GET', 'HEAD'].includes(method)) return route.continue();
          blocked.push([method, url.origin, url.pathname]);
          return route.abort();
        });
        await context.addCookies([
          {
            name: 'cf_admin_at',
            value: session.token,
            url: origin,
            httpOnly: true,
            sameSite: 'Lax',
          },
        ]);
        await run(await context.newPage(), session, requests);
        assert.deepEqual(blocked, [], 'Browser attempted a write or an off-origin request');
      } finally {
        options.daysGate?.resolve();
        options.mismatchesGate?.resolve();
        options.newPeriod?.resolve();
        await context.close();
      }
    }

    await t.test(
      'renders PG schedules and KST observations and opens the selected OPEN scope',
      async () => {
        const mismatchesGate = Promise.withResolvers();
        await scenario(
          async (page, session, requests) => {
            await visit(page, origin, MIXED_HREF + '&status=RESOLVED&type=CANCEL_TOTAL&page=2');
            const table = summaryTable(page);
            await table.waitFor();
            assert.equal(await followUp(page).count(), 0);
            const cell = await cellsByRowAndColumn(table);
            const payout = (date) => cell(date, 'PG 지급 금액');
            const payoutDates = (date) => cell(date, 'PG 지급 예정일');

            assert.deepEqual(await table.getByRole('rowheader').allTextContents(), [
              RANGE.to,
              '2026-11-28',
              '2026-11-27',
              '2026-11-26',
              RANGE.from,
            ]);
            await exact(payout(RANGE.to), '29,100원').waitFor();
            await exact(payout(RANGE.to), '마지막 수집 성공분').waitFor();
            assert.equal(await cell(RANGE.to, '수집·대사 실행 상태').textContent(), '수집 완료');
            assert.equal(await cell(RANGE.to, '매출일 (KST)').textContent(), RANGE.to);
            const collectedTime = cell(RANGE.to, '마지막 PG 수집 성공 (KST)').locator('time');
            assert.equal(await collectedTime.getAttribute('datetime'), CAPTURED_AT);
            assert.match(await collectedTime.textContent(), /26\. 11\. 30\. 오전 1:30:00/);
            assert.deepEqual(
              await dateTimes(payoutDates(RANGE.to)),
              SCHEDULE_DATES.map((date) => [date, date]),
            );
            await exact(payoutDates(RANGE.to), '예정일 없는 거래 1건').waitFor();

            await exact(payout('2026-11-28'), '-420원').waitFor();
            await exact(payout('2026-11-28'), '마지막 수집 성공분').waitFor();
            assert.equal(
              await cell('2026-11-28', '수집·대사 실행 상태').textContent(),
              '실행 실패',
            );
            assert.equal(await cell('2026-11-28', '미해결 불일치').textContent(), '2');
            assert.deepEqual(await dateTimes(payoutDates('2026-11-28')), [
              ['2026-12-02', '2026-12-02'],
            ]);
            assert.equal(await payoutDates('2026-11-28').textContent(), '2026-12-02');

            assert.equal(
              await cell('2026-11-27', '수집·대사 실행 상태').textContent(),
              '실행 실패',
            );
            assert.equal(await payout('2026-11-27').textContent(), '수집 성공 기록 없음');
            assert.equal(await payoutDates('2026-11-27').textContent(), '예정일 미수집');
            assert.equal(await cell('2026-11-27', '마지막 PG 수집 성공 (KST)').textContent(), '—');
            assert.equal(
              await rowFor(table, '2026-11-26').getByRole('cell').textContent(),
              '미수집',
            );
            await exact(payout(RANGE.from), '0원').waitFor();
            await exact(payout(RANGE.from), '마지막 수집 성공분').waitFor();
            assert.equal(await cell(RANGE.from, '거래 수').textContent(), '0');
            assert.equal(await payoutDates(RANGE.from).textContent(), '수집 거래 0건');

            const explanation = await summary(page).locator('#settlement-days-source').innerText();
            assert.match(explanation, /매출일별 마지막 수집 성공분의 합계/);
            assert.match(explanation, /마지막 수집 성공분의 토스페이먼츠 정산 자료/);
            assert.match(explanation, /매출일 조회 기간 밖의 날짜도 표시합니다/);
            assert.match(
              explanation,
              /실제 입금 여부·시각·금액은 수취 계좌 거래 내역에서 확인합니다/,
            );
            assert.equal(await table.getByRole('columnheader', { name: /은행 입금/ }).count(), 0);
            assert.equal(
              await page.evaluate((dates) => {
                const stored = [JSON.stringify(localStorage), JSON.stringify(sessionStorage)];
                return stored.some((storage) => dates.some((date) => storage.includes(date)));
              }, SCHEDULE_DATES),
              false,
            );

            mismatchesGate.resolve();
            await exact(mismatchTable(page), 'fixture3***').waitFor();
            await exact(mismatchTable(page), '$1.25').waitFor();
            await exact(mismatchTable(page), '-$1.50').waitFor();
            const link = followUp(page);
            assert.equal(await link.getAttribute('href'), OPEN_HREF);
            await link.hover();
            assert.equal(
              requests.some(
                (url) =>
                  url.pathname === '/settlements' && url.searchParams.get('status') === 'OPEN',
              ),
              false,
            );
            // The App Router scrolls the hash target after updating history.
            await page.evaluate(() => {
              const scrollIntoView = Element.prototype.scrollIntoView;
              Element.prototype.scrollIntoView = function (...args) {
                if (this.id === 'settlement-mismatches')
                  this.setAttribute('data-anchor-scrolled', '');
                return scrollIntoView.apply(this, args);
              };
            });
            const [read] = await Promise.all([
              waitForRead(page, MISMATCHES_PATH, (params) => params.get('status') === 'OPEN'),
              link.click(),
            ]);
            await page.waitForURL(origin + OPEN_HREF);
            assert.equal(read.status(), 200);
            assert.equal(read.request().method(), 'GET');
            assert.deepEqual(Object.fromEntries(new URL(read.url()).searchParams), {
              ...OPEN_QUERY,
              size: '20',
            });
            assert.deepEqual(
              session.reads.filter(({ path }) => path === MISMATCHES_PATH).at(-1).params,
              {
                ...OPEN_QUERY,
                size: '20',
              },
            );
            await exact(mismatchTable(page), 'fixture2***').waitFor();
            await exact(mismatchTable(page), '미해결').waitFor();
            await exact(mismatchTable(page), '12,000원').waitFor();
            assert.equal(await exact(mismatchTable(page), 'fixture3***').count(), 0);
            const target = page.getByRole('heading', { name: '대사 불일치', exact: true });
            assert.equal(await target.getAttribute('id'), new URL(page.url()).hash.slice(1));
            await target.and(page.locator('[data-anchor-scrolled]')).waitFor();
            const filters = page.getByRole('form', { name: '정산 조회 조건' });
            assert.equal(await filters.locator('select[name="status"]').inputValue(), 'OPEN');
            assert.equal(await filters.locator('select[name="type"]').inputValue(), '');
          },
          { mismatchesGate },
        );
      },
    );

    await t.test(
      'isolates unavailable schedule evidence from successful collection totals',
      async () => {
        const missingDate = '2026-11-28';
        const countMismatch = '2026-11-27';
        const malformed = '2026-11-26';
        const { payoutSchedule: malformedSchedule, ...legacyDay } = observedDay;
        await scenario(
          async (page) => {
            await visit(page, origin);
            const table = summaryTable(page);
            await table.waitFor();
            const cell = await cellsByRowAndColumn(table);
            const payoutDates = (date) => cell(date, 'PG 지급 예정일');

            assert.equal(await cell(RANGE.to, '수집·대사 실행 상태').textContent(), '수집 중');
            assert.deepEqual(
              await dateTimes(payoutDates(RANGE.to)),
              SCHEDULE_DATES.map((date) => [date, date]),
            );
            assert.equal(await payoutDates(missingDate).textContent(), '예정일 없는 거래 1건');
            assert.match(
              await payoutDates(countMismatch).innerText(),
              /^지급 예정일 표시 불가\s+수집 거래 수 불일치$/,
            );
            for (const date of [countMismatch, malformed, RANGE.from]) {
              assert.deepEqual(await dateTimes(payoutDates(date)), []);
              await exact(cell(date, 'PG 지급 금액'), '29,100원').waitFor();
            }
            for (const date of [malformed, RANGE.from]) {
              assert.equal(await payoutDates(date).textContent(), '지급 예정일 표시 불가');
            }
            assert.equal(await summary(page).getByRole('alert').count(), 0);
            await exact(mismatchTable(page), 'fixture2***').waitFor();
          },
          {
            days: [
              { ...observedDay, status: metadata('COLLECTING', '수집 중') },
              { ...mixedDays[1], payoutSchedule: schedule(mixedDays[1].collectedAt, [], 1) },
              { ...observedDay, soldDate: countMismatch, payoutSchedule: null },
              {
                ...observedDay,
                soldDate: malformed,
                payoutSchedule: { ...malformedSchedule, dates: ['2026-12-05', '2026-12-05'] },
              },
              { ...legacyDay, soldDate: RANGE.from },
            ],
          },
        );
      },
    );

    await t.test('retries a 503 on the payout summary independently of mismatches', async () => {
      await scenario(
        async (page, session) => {
          const [failure] = await Promise.all([waitForRead(page, DAYS_PATH), visit(page, origin)]);
          assert.equal(failure.status(), 503);
          await exact(summary(page).getByRole('alert'), SUMMARY_ERROR).waitFor();
          assert.equal(await summaryTable(page).count(), 0);
          assert.equal(await exact(summary(page), '미수집').count(), 0);
          assert.equal(await exact(summary(page), '0원').count(), 0);
          await exact(mismatchTable(page), 'fixture2***').waitFor();
          await followUp(page).waitFor();
          const [retry] = await Promise.all([
            waitForRead(page, DAYS_PATH),
            summary(page).getByRole('button', { name: '다시 조회', exact: true }).click(),
          ]);
          assert.equal(retry.status(), 200);
          await exact(summaryTable(page), '29,100원').waitFor();
          await exact(summaryTable(page), SCHEDULE_DATES[0]).waitFor();
          assert.equal(await summary(page).getByRole('alert').count(), 0);
          assert.equal(await exact(mismatchTable(page), 'fixture2***').count(), 1);
          assert.deepEqual(
            session.reads.filter(({ path }) => path === DAYS_PATH).map(({ params }) => params),
            [RANGE, RANGE],
          );
          assert.equal(session.reads.filter(({ path }) => path === MISMATCHES_PATH).length, 1);
        },
        { dayStatuses: [503] },
      );
    });

    await t.test(
      'recovers the latest resolved mismatches independently of the payout snapshot',
      async () => {
        await scenario(
          async (page, session) => {
            const mismatchSection = page.getByRole('region', { name: '대사 불일치', exact: true });
            const filters = page.getByRole('form', { name: '정산 조회 조건' });
            const resolvedQuery = { ...RANGE, status: 'RESOLVED', page: '0', size: '20' };
            const isResolvedRead = (params) => params.get('status') === resolvedQuery.status;
            await visit(page, origin, OPEN_HREF);
            const open = mismatchTable(page).getByRole('row').filter({ hasText: 'fixture2***' });
            await exact(open, '미해결').waitFor();

            // 같은 기간의 해결 목록만 조회 실패한다. 지급 요약은 마지막 대사의 성공 관측을 보존한다.
            session.mismatchStatuses.push(503);
            await filters.locator('select[name="status"]').selectOption('RESOLVED');
            const [failure] = await Promise.all([
              waitForRead(page, MISMATCHES_PATH, isResolvedRead),
              filters.getByRole('button', { name: '조회', exact: true }).click(),
            ]);
            assert.equal(failure.status(), 503);
            assert.deepEqual(
              Object.fromEntries(new URL(failure.url()).searchParams),
              resolvedQuery,
            );
            const alert = mismatchSection.getByRole('alert');
            await exact(alert, '불러오지 못했습니다. 잠시 후 다시 시도해 주세요.').waitFor();
            const failedUrl = page.url();
            assert.equal(await mismatchTable(page).count(), 0);
            assert.equal(
              await exact(mismatchSection, '조회 조건에 맞는 불일치가 없습니다.').count(),
              0,
            );

            const summaryCells = async () => {
              const table = summaryTable(page);
              await table.waitFor();
              const cell = await cellsByRowAndColumn(table);
              const day = openMismatch.soldDate;
              return {
                payout: await cell(day, 'PG 지급 금액').innerText(),
                schedule: await cell(day, 'PG 지급 예정일').innerText(),
                lastCount: await cell(day, '미해결 불일치').innerText(),
                collected: await dateTimes(cell(day, '마지막 PG 수집 성공 (KST)')),
              };
            };
            const observed = await summaryCells();
            assert.equal(observed.payout, '-420원\n마지막 수집 성공분');
            assert.equal(observed.schedule, '2026-12-02');
            assert.equal(observed.lastCount, '2');
            assert.equal(observed.collected[0]?.[0], mixedDays[1].collectedAt);

            // 경쟁 운영자가 해소한 행을 같은 ID로 제공한다. 수집 스냅숏의 건수는 마지막 대사 값이다.
            const resolutionNote = '합성 원화 PG 자료 비교로 확인';
            session.mismatchRows = [
              resolvedMismatch,
              {
                ...openMismatch,
                status: metadata('RESOLVED', '해결'),
                resolution: metadata('MANUAL', '직접 확인 후 해소'),
                resolutionNote,
                resolvedAt: '2026-11-30T02:00:00Z',
              },
            ];
            const readsBeforeRetry = session.reads.length;
            const [retry] = await Promise.all([
              waitForRead(page, MISMATCHES_PATH, isResolvedRead),
              alert.getByRole('button', { name: '다시 조회', exact: true }).click(),
            ]);
            assert.equal(retry.status(), 200);
            assert.equal(retry.request().method(), 'GET');
            assert.deepEqual(Object.fromEntries(new URL(retry.url()).searchParams), resolvedQuery);
            assert.equal(page.url(), failedUrl);

            const table = mismatchTable(page);
            const krwRow = table.getByRole('row').filter({ hasText: 'fixture2***' });
            await exact(krwRow, resolutionNote).waitFor();
            await exact(krwRow, '해결').waitFor();
            await exact(krwRow, '직접 확인 후 해소').waitFor();
            assert.equal(await exact(krwRow, '미해결').count(), 0);
            assert.equal(await krwRow.locator('time[datetime="2026-11-30T02:00:00Z"]').count(), 1);
            const usdRow = table.getByRole('row').filter({ hasText: 'fixture3***' });
            const headers = await table.getByRole('columnheader').allTextContents();
            const comparison = (row) =>
              Promise.all(
                ['결제 기록 금액', 'PG 금액'].map((label) =>
                  row.locator('th, td').nth(headers.indexOf(label)).innerText(),
                ),
              );
            assert.deepEqual(await comparison(krwRow), ['12,000원', '11,500원']);
            assert.deepEqual(await comparison(usdRow), ['$1.25', '-$1.50']);
            assert.equal(await table.getByRole('button', { name: /^직접 해소/ }).count(), 0);
            assert.equal(await exact(mismatchSection, '불일치를 해소했습니다.').count(), 0);
            assert.equal(await alert.count(), 0);

            assert.deepEqual(await summaryCells(), observed);
            const explanation = summary(page).locator('#settlement-days-source');
            assert.match(
              await explanation.innerText(),
              /실제 입금 여부·시각·금액은 수취 계좌 거래 내역에서 확인합니다/,
            );
            assert.equal(
              await summaryTable(page).getByRole('columnheader', { name: /입금/ }).count(),
              0,
            );
            assert.equal(
              await summaryTable(page)
                .getByText(/미입금|입금 완료/)
                .count(),
              0,
            );
            assert.deepEqual(session.reads.slice(readsBeforeRetry), [
              { path: MISMATCHES_PATH, params: resolvedQuery },
            ]);
          },
          { mismatchRows: [resolvedMismatch, openMismatch] },
        );
      },
    );

    for (const locale of ['en-US', 'ko-KR']) {
      await t.test(
        `keeps payout and mismatch evidence separate in a ${locale} browser`,
        async () => {
          const foreignScheduleDate = '2026-12-09';
          const usdMismatchFixture = { ...resolvedMismatch, soldDate: RANGE.to };
          const krwMismatchFixture = { ...openMismatch, soldDate: RANGE.to };
          const foreignDay = {
            ...observedDay,
            pgAmountTotal: { amount: 100_000, currency: 'USD' },
            feeTotal: { amount: 1_235, currency: 'USD' },
            payOutTotal: { amount: 98_765, currency: 'USD' },
            itemCount: 1,
            payoutSchedule: schedule(CAPTURED_AT, [foreignScheduleDate], 0),
          };

          await scenario(
            async (page, session) => {
              const payoutRegion = summary(page);
              const filters = page.getByRole('form', { name: '정산 조회 조건' });
              const usdMismatch = mismatchTable(page)
                .getByRole('row')
                .filter({ has: exact(page, usdMismatchFixture.paymentKey) });
              const [wrongCurrency] = await Promise.all([
                waitForRead(page, DAYS_PATH),
                visit(page, origin, MIXED_HREF + '&status=RESOLVED'),
              ]);
              assert.equal(await page.evaluate(() => navigator.language), locale);
              assert.equal(wrongCurrency.status(), 200);
              assert.deepEqual((await wrongCurrency.json()).dataBody, [foreignDay]);
              await exact(payoutRegion.getByRole('alert'), SUMMARY_ERROR).waitFor();
              assert.equal(await summaryTable(page).count(), 0);
              await exact(usdMismatch, '$1.25').waitFor();
              await exact(usdMismatch, '-$1.50').waitFor();
              assert.equal(await exact(page, '$987.65').count(), 0);
              assert.equal(await exact(page, foreignScheduleDate).count(), 0);
              assert.equal(
                await page.locator(`time[datetime="${foreignScheduleDate}"]`).count(),
                0,
              );

              session.days = mixedDays;
              const readsBeforeRetry = session.reads.length;
              const [retry] = await Promise.all([
                waitForRead(page, DAYS_PATH),
                payoutRegion.getByRole('button', { name: '다시 조회', exact: true }).click(),
              ]);
              assert.equal(retry.status(), 200);
              assert.deepEqual(session.reads.slice(readsBeforeRetry), [
                { path: DAYS_PATH, params: RANGE },
              ]);
              const table = summaryTable(page);
              await exact(table, '29,100원').waitFor();
              const cell = await cellsByRowAndColumn(table);
              const payoutDates = cell(RANGE.to, 'PG 지급 예정일');
              const expectedDates = SCHEDULE_DATES.map((date) => [date, date]);
              assert.deepEqual(await dateTimes(payoutDates), expectedDates);
              assert.equal(await exact(table, '$1.25').count(), 0);
              assert.equal(await exact(usdMismatch, '$1.25').count(), 1);
              for (const date of SCHEDULE_DATES) {
                assert.equal(await usdMismatch.locator(`time[datetime="${date}"]`).count(), 0);
              }

              await filters.locator('select[name="status"]').selectOption('OPEN');
              const [read] = await Promise.all([
                waitForRead(page, MISMATCHES_PATH, (params) => params.get('status') === 'OPEN'),
                filters.getByRole('button', { name: '조회', exact: true }).click(),
              ]);
              assert.equal(read.status(), 200);
              await exact(mismatchTable(page), krwMismatchFixture.paymentKey).waitFor();
              await exact(mismatchTable(page), '12,000원').waitFor();
              assert.equal(await usdMismatch.count(), 0);
              assert.equal(await exact(page, '$1.25').count(), 0);
              assert.equal(await exact(page, '-$1.50').count(), 0);
              assert.equal(await exact(page, '$987.65').count(), 0);
              assert.equal(await exact(page, foreignScheduleDate).count(), 0);
              assert.equal(
                await page.locator(`time[datetime="${foreignScheduleDate}"]`).count(),
                0,
              );
              assert.equal(await exact(table, '29,100원').count(), 1);
              assert.deepEqual(await dateTimes(payoutDates), expectedDates);
            },
            { locale, days: [foreignDay], mismatchRows: [krwMismatchFixture, usdMismatchFixture] },
          );
        },
      );
    }

    await t.test('preserves local role denial before either settlement request', async () => {
      await scenario(
        async (page, session, requests) => {
          await visit(page, origin);
          await exact(page, FORBIDDEN).waitFor();
          assert.equal(await summary(page).count(), 0);
          assert.equal(await mismatchTable(page).count(), 0);
          assert.deepEqual(session.reads, []);
          assert.ok(requests.every((url) => !url.pathname.startsWith(DAYS_PATH)));
        },
        {},
        'STAFF',
      );
    });

    await t.test(
      'hides the available mismatch and link when the BFF returns 403 for summary',
      async () => {
        const daysGate = Promise.withResolvers();
        await scenario(
          async (page) => {
            const read = waitForRead(page, DAYS_PATH);
            void read.catch(() => {});
            await visit(page, origin);
            await exact(mismatchTable(page), 'fixture2***').waitFor();
            await followUp(page).waitFor();
            daysGate.resolve();
            assert.equal((await read).status(), 403);
            await exact(page, FORBIDDEN).waitFor();
            assert.equal(await summary(page).count(), 0);
            assert.equal(await mismatchTable(page).count(), 0);
            assert.equal(await page.getByRole('link', { name: FOLLOW_UP, exact: true }).count(), 0);
            assert.equal(await exact(page, SUMMARY_ERROR).count(), 0);
          },
          { daysGate, dayStatuses: [403] },
        );
      },
    );

    await t.test('discards the prior period values while the selected period loads', async () => {
      const newPeriod = Promise.withResolvers();
      await scenario(
        async (page, session) => {
          await visit(page, origin);
          await exact(summaryTable(page), '29,100원').waitFor();
          await exact(mismatchTable(page), 'fixture2***').waitFor();
          await page.getByLabel('시작일', { exact: true }).fill(NEW_RANGE.from);
          await page.getByLabel('종료일', { exact: true }).fill(NEW_RANGE.to);
          await page.getByRole('button', { name: '조회', exact: true }).click();
          await page.waitForURL((url) => url.searchParams.get('from') === NEW_RANGE.from);
          await exact(summary(page), '불러오는 중…').waitFor();
          assert.equal(await summaryTable(page).count(), 0);
          assert.equal(await mismatchTable(page).count(), 0);
          assert.equal(await followUp(page).count(), 0);

          newPeriod.resolve();
          await exact(summaryTable(page), '789원').waitFor();
          await exact(summaryTable(page), NEW_SCHEDULE_DATE).waitFor();
          assert.equal(await exact(summaryTable(page), '29,100원').count(), 0);
          assert.equal(await exact(summaryTable(page), SCHEDULE_DATES[0]).count(), 0);
          assert.equal(await exact(summaryTable(page), '0원').count(), 0);
          assert.deepEqual(await summaryTable(page).getByRole('rowheader').allTextContents(), [
            NEW_RANGE.from,
          ]);
          assert.equal(
            await followUp(page).getAttribute('href'),
            '/settlements?' +
              new URLSearchParams({ ...NEW_RANGE, status: 'OPEN', page: '0' }) +
              '#settlement-mismatches',
          );
          assert.deepEqual(
            session.reads.filter(({ path }) => path === DAYS_PATH).map(({ params }) => params),
            [RANGE, NEW_RANGE],
          );
        },
        { newPeriod },
      );
    });
  },
);

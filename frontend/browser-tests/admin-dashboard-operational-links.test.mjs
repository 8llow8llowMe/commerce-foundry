// frontend/ 에서 GATEWAY_URL=http://127.0.0.1:1 pnpm --filter @cf/admin build 후 실행한다.
// Node 24, 로컬 Chromium, NODE_PATH에 있는 playwright-core가 필요하다.
// CHROMIUM_PATH=/usr/bin/chromium node --test browser-tests/admin-dashboard-operational-links.test.mjs

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  CONVERSATIONS,
  LOOPBACK,
  LOW_STOCK,
  ORDERS,
  lowStocks,
  paidOrders,
  preparingOrders,
  startOperationalLinksGateway,
  waitingConversations,
} from './fixtures/admin-dashboard-operational-links-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright-core');

const tasks = {
  paid: {
    title: '결제 완료 주문',
    href: '/orders?status=PAID',
    pathname: ORDERS,
    filters: { status: 'PAID', page: '0' },
    rows: paidOrders.map(({ orderName }) => orderName),
    heading: '주문',
    unit: '건',
    empty: '조건에 맞는 주문이 없습니다.',
  },
  preparing: {
    title: '상품 준비 중 주문',
    href: '/orders?status=PREPARING',
    pathname: ORDERS,
    filters: { status: 'PREPARING', page: '0' },
    rows: preparingOrders.map(({ orderName }) => orderName),
    heading: '주문',
    unit: '건',
  },
  handoff: {
    title: '상담 이관 대기',
    href: '/support/conversations?status=WAITING_AGENT&page=0',
    pathname: CONVERSATIONS,
    filters: { status: 'WAITING_AGENT', page: '0' },
    rows: waitingConversations.map(({ id }) => `#${id}`),
    heading: '상담 인박스',
    unit: '건',
  },
  lowStock: {
    title: '품절 임박 SKU',
    href: '/stocks/low',
    pathname: LOW_STOCK,
    filters: { page: '0' },
    rows: lowStocks.map(({ productName }) => productName),
    heading: '품절 임박 SKU',
    unit: '개',
  },
};

const failed = '업무 건수를 불러오지 못했습니다.';
const forbidden = '조회 권한이 없습니다.';
const unauthorized = '로그인이 만료되었습니다. 다시 로그인해 주세요.';
const exact = (scope, text) => scope.getByText(text, { exact: true });
const retry = (section) =>
  section.getByRole('button', { name: '업무 건수 다시 불러오기', exact: true });
const signIn = (section) => section.getByRole('link', { name: '다시 로그인', exact: true });

async function launchAdmin(t, gatewayOrigin) {
  const runtime = await mkdtemp(join(tmpdir(), 'cf-operational-links-'));
  let child;
  let closed;
  let logs = '';
  t.after(async () => {
    try {
      if (child?.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      await closed;
    } finally {
      await rm(runtime, { recursive: true, force: true, maxRetries: 3 });
    }
  });

  const next = join(import.meta.dirname, '../apps/admin/.next');
  const cwd = join(runtime, 'apps/admin');
  await cp(join(next, 'standalone'), runtime, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !basename(source).startsWith('.env'),
  });
  await cp(join(next, 'static'), join(cwd, '.next/static'), { recursive: true });
  await cp(join(next, '../public'), join(cwd, 'public'), { recursive: true });

  // Next standalone treats PORT=0 as its default port.
  const probe = createServer();
  probe.listen(0, LOOPBACK);
  await once(probe, 'listening');
  const { port } = probe.address();
  await new Promise((resolve) => probe.close(resolve));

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
  closed = new Promise((resolve) => {
    child.once('close', (exitCode, signal) => {
      resolve();
      ready.reject(new Error(`Next exited (${exitCode ?? signal})\n${logs}`));
    });
  });
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (chunk) => {
      logs = (logs + chunk).slice(-8_000);
      if (logs.includes('Ready in')) ready.resolve();
    });
  }
  await Promise.race([
    ready.promise,
    delay(30_000, null, { ref: false }).then(() => assert.fail(`Next startup timed out\n${logs}`)),
  ]);
  return { origin: `http://${LOOPBACK}:${port}`, logs: () => logs };
}

function card(section, task) {
  return section.getByRole('listitem').filter({
    has: section.page().getByRole('heading', { name: task.title, exact: true }),
  });
}

function cardLink(section, task) {
  return card(section, task).getByRole('link', { name: `${task.title} 목록 보기`, exact: true });
}

async function expectCard(section, task, value, linkVisible) {
  const item = card(section, task);
  await exact(item, value).waitFor({ state: 'visible' });
  assert.deepEqual(await item.locator(':scope > p').allTextContents(), [value], task.title);
  const link = cardLink(section, task);
  if (linkVisible) {
    await link.waitFor({ state: 'visible' });
    assert.equal(await link.getAttribute('href'), task.href);
  } else {
    assert.equal(await item.getByRole('link').count(), 0, task.title);
  }
}

function expectReadyCard(section, task, count = task.rows.length) {
  return expectCard(section, task, `${count}${task.unit}`, true);
}

function requestShape(url, size) {
  const params = new URLSearchParams(url.search);
  if (size !== undefined) params.set('size', size);
  params.sort();
  return url.pathname + '?' + params.toString();
}

function expectedRequest(task, size) {
  const params = new URLSearchParams({ ...task.filters, size });
  params.sort();
  return task.pathname + '?' + params.toString();
}

function expectCountReads(reads, role, statuses = {}) {
  const expected = Object.entries(tasks)
    .filter(([key]) => role !== 'STAFF' || key !== 'lowStock')
    .map(([key, task]) => [expectedRequest(task, '1'), statuses[key] ?? 200, role]);
  assert.deepEqual(
    reads.map(({ url, status, role }) => [requestShape(url), status, role]).sort(),
    expected.sort(),
  );
}

async function followCard(page, gateway, section, task, countReads, role, zero = false) {
  const origin = new URL(page.url()).origin;
  const main = page.getByRole('main');
  const homeRead = countReads.find(({ url }) => requestShape(url) === expectedRequest(task, '1'));
  assert.ok(homeRead, task.title);

  const start = gateway.reads.length;
  const [response] = await Promise.all([
    page.waitForResponse((result) => new URL(result.url()).pathname === task.pathname),
    cardLink(section, task).click(),
  ]);
  await page.waitForURL(origin + task.href);
  assert.equal(response.status(), 200);
  assert.equal(response.request().method(), 'GET');

  const browserRead = new URL(response.url());
  assert.equal(browserRead.origin, origin);
  assert.equal(requestShape(browserRead), expectedRequest(task, '20'));
  assert.equal(requestShape(browserRead, '1'), requestShape(homeRead.url));
  const listReads = gateway.reads.slice(start);
  assert.equal(listReads.length, 1, task.title);
  assert.equal(requestShape(listReads[0].url), requestShape(browserRead));
  assert.equal(listReads[0].status, 200);
  assert.equal(listReads[0].role, role);

  await main.getByRole('heading', { name: task.heading, exact: true }).waitFor();
  if (task.pathname === ORDERS) {
    assert.equal(
      await main.getByLabel('주문 상태', { exact: true }).inputValue(),
      task.filters.status,
    );
    for (const label of ['주문일 시작', '주문일 끝']) {
      assert.equal(await main.getByLabel(label, { exact: true }).inputValue(), '');
    }
  }
  if (task.pathname === CONVERSATIONS) {
    const waiting = main.getByRole('link', { name: '수락 대기', exact: true });
    assert.equal(await waiting.getAttribute('aria-current'), 'page');
    assert.equal(await main.getByRole('combobox', { name: /대기 시간/ }).inputValue(), '');
  }
  if (zero) {
    await exact(main, task.empty).waitFor({ state: 'visible' });
    return;
  }
  const table = main.getByRole('table');
  for (const name of task.rows) await exact(table, name).waitFor({ state: 'visible' });
  assert.equal(await table.locator('tbody').getByRole('row').count(), task.rows.length);
  await exact(main, `${task.rows.length}건`).waitFor({ state: 'visible' });
}

test('어드민 오늘 할 일 조회와 목록 연결 (#225)', { timeout: 120_000 }, async (t) => {
  const gateway = await startOperationalLinksGateway();
  t.after(() => gateway.close());
  const admin = await launchAdmin(t, gateway.origin);
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });
  t.after(() => browser.close());

  async function withPage(subtest, role, scenarios, verify) {
    gateway.setScenarios(scenarios);
    const context = await browser.newContext({ serviceWorkers: 'block' });
    const blocked = [];
    try {
      context.setDefaultTimeout(10_000);
      await context.route(/^https?:\/\//, (route) => {
        const request = route.request();
        const url = new URL(request.url());
        if (url.origin === admin.origin && ['GET', 'HEAD'].includes(request.method())) {
          return route.continue();
        }
        blocked.push(`${request.method()} ${url.origin}${url.pathname}`);
        return route.abort();
      });
      await context.addCookies([
        {
          name: 'cf_admin_at',
          value: gateway.tokenFor(role),
          url: admin.origin,
          httpOnly: true,
          sameSite: 'Lax',
        },
      ]);
      await verify(await context.newPage());
      assert.deepEqual(blocked, [], 'Unexpected browser traffic');
    } catch (cause) {
      subtest.diagnostic(admin.logs());
      throw cause;
    } finally {
      await context.close();
    }
  }

  async function openHome(page) {
    assert.equal((await page.goto(admin.origin, { waitUntil: 'domcontentloaded' })).status(), 200);
    const section = page.getByRole('region', { name: '오늘 할 일', exact: true });
    await card(section, tasks.paid).waitFor({ state: 'visible' });
    return section;
  }

  await t.test('OWNER가 홈 카드 네 개를 눌러 같은 조건의 실제 목록을 읽는다', (subtest) =>
    withPage(subtest, 'OWNER', {}, async (page) => {
      for (const task of Object.values(tasks)) {
        const start = gateway.reads.length;
        const section = await openHome(page);
        for (const other of Object.values(tasks)) await expectReadyCard(section, other);
        const reads = gateway.reads.slice(start);
        expectCountReads(reads, 'OWNER');
        await followCard(page, gateway, section, task, reads, 'OWNER');
      }
    }),
  );

  for (const role of ['MANAGER', 'ADMIN']) {
    await t.test(`${role}가 네 카드의 집계와 링크를 본다`, (subtest) =>
      withPage(subtest, role, {}, async (page) => {
        const start = gateway.reads.length;
        const section = await openHome(page);
        for (const task of Object.values(tasks)) await expectReadyCard(section, task);
        expectCountReads(gateway.reads.slice(start), role);
      }),
    );
  }

  await t.test('STAFF는 주문·상담을 보며 재고 주소에서도 조회하지 않는다', (subtest) =>
    withPage(subtest, 'STAFF', {}, async (page) => {
      const browserStockReads = [];
      page.on('request', (request) => {
        if (new URL(request.url()).pathname === LOW_STOCK) browserStockReads.push(request.url());
      });
      const start = gateway.reads.length;
      const section = await openHome(page);
      await expectCard(section, tasks.lowStock, forbidden, false);
      for (const task of [tasks.paid, tasks.preparing, tasks.handoff]) {
        await expectReadyCard(section, task);
      }
      assert.equal(await retry(section).count(), 0);
      expectCountReads(gateway.reads.slice(start), 'STAFF');

      await page.goto(admin.origin + tasks.lowStock.href);
      const main = page.getByRole('main');
      await exact(main.getByRole('status'), '이 기능을 사용할 권한이 없습니다.').waitFor();
      assert.equal(await main.getByRole('table').count(), 0);
      assert.deepEqual(browserStockReads, [], 'STAFF browser low-stock requests');
      expectCountReads(gateway.reads.slice(start), 'STAFF');
    }),
  );

  await t.test('정상 0건을 표시하고 링크에서 빈 목록을 연다', (subtest) =>
    withPage(subtest, 'OWNER', { paid: 'zero' }, async (page) => {
      const start = gateway.reads.length;
      const section = await openHome(page);
      await expectReadyCard(section, tasks.paid, 0);
      for (const task of [tasks.preparing, tasks.handoff, tasks.lowStock]) {
        await expectReadyCard(section, task);
      }
      assert.equal(await retry(section).count(), 0);
      const reads = gateway.reads.slice(start);
      expectCountReads(reads, 'OWNER');
      await followCard(page, gateway, section, tasks.paid, reads, 'OWNER', true);
    }),
  );

  await t.test('totalElements가 빠진 응답은 오류를 표시하고 링크를 유지한다', (subtest) =>
    withPage(subtest, 'OWNER', { handoff: 'partial' }, async (page) => {
      const start = gateway.reads.length;
      const section = await openHome(page);
      await expectCard(section, tasks.handoff, failed, true);
      for (const task of [tasks.paid, tasks.preparing, tasks.lowStock]) {
        await expectReadyCard(section, task);
      }
      await retry(section).waitFor();
      const reads = gateway.reads.slice(start);
      expectCountReads(reads, 'OWNER');
      await followCard(page, gateway, section, tasks.handoff, reads, 'OWNER');
    }),
  );

  await t.test('503 응답에서도 목록 링크를 유지하고 다시 불러오기로 회복한다', (subtest) =>
    withPage(subtest, 'OWNER', { preparing: 503 }, async (page) => {
      const start = gateway.reads.length;
      const section = await openHome(page);
      await expectCard(section, tasks.preparing, failed, true);
      for (const task of [tasks.paid, tasks.handoff, tasks.lowStock]) {
        await expectReadyCard(section, task);
      }
      expectCountReads(gateway.reads.slice(start), 'OWNER', { preparing: 503 });

      gateway.setScenarios({});
      const startedRetry = gateway.reads.length;
      await retry(section).click();
      await expectReadyCard(section, tasks.preparing);
      await retry(section).waitFor({ state: 'hidden' });
      for (const task of [tasks.paid, tasks.handoff, tasks.lowStock]) {
        await expectReadyCard(section, task);
      }
      expectCountReads(gateway.reads.slice(startedRetry), 'OWNER');
    }),
  );

  await t.test('401·403 카드의 숫자와 목록 링크를 가리고 다른 업무를 표시한다', (subtest) =>
    withPage(subtest, 'OWNER', { handoff: 401, lowStock: 403 }, async (page) => {
      const start = gateway.reads.length;
      const section = await openHome(page);
      await expectCard(section, tasks.handoff, unauthorized, false);
      await expectCard(section, tasks.lowStock, forbidden, false);
      await expectReadyCard(section, tasks.paid);
      await expectReadyCard(section, tasks.preparing);
      await signIn(section).waitFor({ state: 'visible' });
      assert.equal(await signIn(section).getAttribute('href'), '/login');
      assert.equal(await retry(section).count(), 0);
      expectCountReads(gateway.reads.slice(start), 'OWNER', { handoff: 401, lowStock: 403 });
    }),
  );
});

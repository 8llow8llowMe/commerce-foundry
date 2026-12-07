// frontend/ 에서 pnpm --filter @cf/admin build 뒤 실행한다. Node 24와 로컬 Chromium이 필요하다.
// driver_dir=$(mktemp -d)
// npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.62.1
// NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//   node --test apps/admin/src/components/notification/LowStockNotification.browser.mjs
// 포트 3230을 사용 중이면 CF_LOW_STOCK_NOTIFICATION_PORT로 다른 로컬 포트를 지정한다.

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
  COMPLETED_JOB,
  INVALID_EVENT_TITLE,
  JOB_HREF,
  LOOPBACK,
  LOW_STOCK,
  PRODUCT_ID,
  PRODUCT_NAME,
  STOCKS_HREF,
  UNSAFE_LINK_TITLE,
  startLowStockNotificationGateway,
} from './low-stock-notification-browser-gateway.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const port = Number(process.env.CF_LOW_STOCK_NOTIFICATION_PORT ?? 3230);
assert.ok(
  Number.isInteger(port) && port > 0 && port <= 65535,
  'Invalid CF_LOW_STOCK_NOTIFICATION_PORT',
);
const origin = `http://${LOOPBACK}:${port}`;
const PRACTICE_HREF = '/practice';
const READ_PATHS = new Set([API.list, API.unread, API.stream, API.products, API.onboarding]);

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
      ready.reject(new Error(`Next exited (${code ?? signal})\n${logs}`));
      done();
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

async function envelope(response) {
  assert.equal(response.status(), 200, response.url());
  const { dataHeader, dataBody } = await response.json();
  assert.equal(dataHeader.success, true, response.url());
  return dataBody;
}

async function withConsole(t, standalone, browser, role, expectedWrites, run) {
  const gateway = await startLowStockNotificationGateway(role);
  let admin;
  let context;
  let page;
  const blocked = [];
  const writes = [];
  const pageErrors = [];
  t.after(async () => {
    try {
      await context?.close();
    } finally {
      try {
        await admin?.close();
      } finally {
        await gateway.close();
      }
    }
    assert.deepEqual(pageErrors, [], 'The console raised an unexpected page error');
    assert.deepEqual(blocked, [], 'Chromium attempted an unapproved request');
    assert.deepEqual(writes, expectedWrites, 'Browser writes must match the expected request');
    assert.deepEqual(
      gateway.traffic.filter((call) => !call.startsWith('GET ')),
      expectedWrites,
      'Gateway writes must match the expected request',
    );
  });

  try {
    admin = startAdmin(standalone, gateway.origin);
    await admin.ready();
    context = await browser.newContext({ serviceWorkers: 'block' });
    context.setDefaultTimeout(10_000);
    await context.route(/^https?:\/\//, (route) => {
      const request = route.request();
      const url = new URL(request.url());
      const method = request.method();
      const read = method === 'GET' || method === 'HEAD';
      const path = url.pathname + url.search;
      const call = `${method} ${path}`;
      const api = url.pathname === '/api' || url.pathname.startsWith('/api/');
      if (url.origin === origin) {
        if (read && (!api || READ_PATHS.has(path))) return route.continue();
        if (expectedWrites.includes(call)) {
          writes.push(call);
          return route.continue();
        }
      }
      blocked.push(`${method} ${url.origin}${path}`);
      return route.abort();
    });
    await context.routeWebSocket('**/*', (route) => {
      blocked.push('WebSocket ' + route.url());
      return route.close();
    });
    await context.addCookies([
      { name: 'cf_admin_at', value: gateway.token, url: origin, httpOnly: true, sameSite: 'Lax' },
    ]);
    page = await context.newPage();
    page.on('pageerror', (error) => pageErrors.push(error.message));
    await run(page, gateway);
  } catch (error) {
    if (admin) t.diagnostic(admin.logs());
    t.diagnostic(gateway.traffic.join('\n'));
    if (blocked.length) t.diagnostic(blocked.join('\n'));
    const ui = await page
      ?.locator('body')
      .ariaSnapshot({ timeout: 1_000 })
      .catch(() => '');
    if (ui) t.diagnostic(ui.slice(0, 3_200));
    throw error;
  }
}

function notificationUi(page) {
  return {
    bell: page.getByRole('button', { name: '알림', exact: true }),
    oneUnread: page.getByRole('button', { name: '알림, 읽지 않은 알림 1건', exact: true }),
    panel: page.getByRole('region', { name: '알림', exact: true }),
  };
}

async function openPractice(page) {
  const doc = await page.goto(origin + PRACTICE_HREF, { waitUntil: 'domcontentloaded' });
  assert.equal(doc.status(), 200);
  const main = page.getByRole('main');
  await main.getByRole('heading', { name: '샘플 주문으로 업무 연습', exact: true }).waitFor();
  assert.doesNotMatch(await page.evaluate(() => document.cookie), /cf_admin_at/);
}

function notificationRow(page, panel, title) {
  return panel.getByRole('listitem').filter({ has: page.getByText(title, { exact: true }) });
}

async function openActivePanel(page) {
  const [stream, initialList, initialCount] = await Promise.all([
    apiResponse(page, API.stream),
    apiResponse(page, API.list),
    apiResponse(page, API.unread),
    openPractice(page),
  ]);
  assert.deepEqual((await envelope(initialList)).contents, [COMPLETED_JOB]);
  assert.equal((await envelope(initialCount)).count, 0);
  assert.equal(stream.status(), 200);
  assert.match(stream.headers()['content-type'], /^text\/event-stream\b/);
  assert.equal(await stream.request().headerValue('authorization'), null);

  const { bell, panel } = notificationUi(page);
  const [list, count] = await Promise.all([
    apiResponse(page, API.list),
    apiResponse(page, API.unread),
    bell.click(),
  ]);
  assert.deepEqual((await envelope(list)).contents, [COMPLETED_JOB]);
  assert.equal((await envelope(count)).count, 0);
  await panel.getByRole('link', { name: COMPLETED_JOB.title, exact: true }).waitFor();
}

async function verifyWarningToast(page) {
  const toastLink = page.getByRole('link', { name: '보기', exact: true });
  await toastLink.waitFor();
  const toast = toastLink.locator('..');
  await toast.getByText(LOW_STOCK.title, { exact: true }).waitFor();
  assert.match(await toast.textContent(), /재고 · 주의/);
  assert.equal(await toastLink.getAttribute('href'), STOCKS_HREF);
  await page
    .getByRole('status')
    .filter({ hasText: `재고: ${LOW_STOCK.title}` })
    .waitFor({ state: 'attached' });
}

async function verifyLowStock(page, gateway) {
  await openActivePanel(page);
  const { bell, oneUnread, panel } = notificationUi(page);
  const completed = notificationRow(page, panel, COMPLETED_JOB.title);
  await completed.getByText('작업 완료', { exact: false }).waitFor();
  assert.equal(
    await completed
      .getByRole('link', { name: COMPLETED_JOB.title, exact: true })
      .getAttribute('href'),
    JOB_HREF,
  );
  assert.equal(await completed.getByRole('button').count(), 0);

  const noticeLists = gateway.traffic.filter((call) => call === `GET ${API.list}`).length;
  const count = apiResponse(page, API.unread);
  gateway.emitLowStock();
  const [countAfterEvent] = await Promise.all([count, verifyWarningToast(page)]);

  await oneUnread.waitFor();
  const row = notificationRow(page, panel, LOW_STOCK.title);
  const link = row.getByRole('link', { name: LOW_STOCK.title, exact: true });
  const readButton = row.getByRole('button', { name: `${LOW_STOCK.title} 읽음으로 표시` });
  await readButton.waitFor();
  assert.equal(await link.getAttribute('href'), STOCKS_HREF);
  assert.match(await row.textContent(), /읽지 않음 · 재고 · 주의/);
  assert.equal(await panel.getByRole('listitem').count(), 2);
  assert.equal((await envelope(countAfterEvent)).count, 1);
  assert.equal(gateway.traffic.filter((call) => call === `GET ${API.list}`).length, noticeLists);
  assert.ok(
    !gateway.traffic.includes(`GET ${API.products}`),
    'Product lookup preceded opening the notice',
  );
  assert.ok(!gateway.traffic.includes(`POST ${API.read}`), 'Notice was read before opening it');

  const [read, products, countAfterRead] = await Promise.all([
    apiResponse(page, API.read, 'POST'),
    apiResponse(page, API.products),
    apiResponse(page, API.unread),
    link.click(),
  ]);
  assert.deepEqual(await envelope(read), { ...LOW_STOCK, read: true });
  assert.equal(await read.request().headerValue('origin'), origin);
  assert.equal(await read.request().headerValue('authorization'), null);
  assert.equal((await envelope(countAfterRead)).count, 0);
  await page.waitForURL(origin + STOCKS_HREF);

  const main = page.getByRole('main');
  await main.getByRole('heading', { name: '재고', exact: true }).waitFor();
  await main.getByText('재고를 볼 상품을 고르세요.', { exact: true }).waitFor();
  await main.getByRole('searchbox', { name: '상품명 검색', exact: true }).waitFor();
  assert.equal((await envelope(products)).contents[0].productId, PRODUCT_ID);
  const product = main.getByRole('link', { name: `${PRODUCT_NAME} 판매중 · SKU 2`, exact: true });
  await product.waitFor();
  assert.equal(await product.getAttribute('href'), `${STOCKS_HREF}/${PRODUCT_ID}`);

  await panel.waitFor({ state: 'hidden' });
  await bell.click();
  await row.waitFor();
  assert.equal(await readButton.count(), 0);
  assert.doesNotMatch(await row.textContent(), /읽지 않음/);
  assert.equal(
    await panel.getByRole('button', { name: '모두 읽음', exact: true }).isDisabled(),
    true,
  );
}

async function verifyMalformed(page, gateway) {
  await openActivePanel(page);
  const { oneUnread, panel } = notificationUi(page);
  const listResponse = apiResponse(page, API.list);
  const countResponse = apiResponse(page, API.unread);
  gateway.emitMalformed();
  const [list, count] = await Promise.all([listResponse, countResponse]);
  assert.equal((await envelope(list)).contents[0].title, UNSAFE_LINK_TITLE);
  assert.equal((await envelope(count)).count, 1);

  await oneUnread.waitFor();
  const row = notificationRow(page, panel, UNSAFE_LINK_TITLE);
  await row.getByText(UNSAFE_LINK_TITLE, { exact: true }).waitFor();
  assert.equal(await row.getByRole('link').count(), 0);
  assert.equal(await page.getByText(INVALID_EVENT_TITLE, { exact: true }).count(), 0);
  assert.equal(await page.getByRole('button', { name: '알림 닫기', exact: true }).count(), 0);
  assert.equal(page.url(), origin + PRACTICE_HREF);
}

async function verifyForbidden(page, gateway) {
  await Promise.all([
    page.waitForRequest((request) => request.url() === origin + API.stream),
    openPractice(page),
  ]);
  const navigations = [];
  page.on('framenavigated', (frame) => {
    if (frame === page.mainFrame()) navigations.push(frame.url());
  });

  const main = page.getByRole('main');
  const practice = main.getByRole('listitem').filter({
    has: page.getByRole('heading', { name: '주문 준비 → 송장 입력', exact: true }),
  });
  await practice.getByRole('button', { name: '이 연습 시작', exact: true }).click();
  const step = main.getByRole('heading', { name: '1단계 · 주문 확인', exact: true });
  await step.waitFor();

  const { bell, panel } = notificationUi(page);
  await bell.click();
  const [denied] = await Promise.all([apiResponse(page, API.stream), gateway.rejectStream()]);
  assert.equal(denied.status(), 403);
  assert.equal((await denied.json()).dataHeader.resultCode, 'SECURITY_005');
  const message = '운영자 권한이 없어 알림을 받지 못합니다.';
  const notice = panel.getByRole('status').filter({ hasText: message });
  await notice.waitFor();
  assert.equal((await notice.textContent()).trim(), message);
  // Allow the other forbidden reads to finish after the stream's failure reaches the panel.
  const [list, count] = await Promise.all([
    apiResponse(page, API.list),
    apiResponse(page, API.unread),
    Promise.resolve().then(() => gateway.releaseDeniedReads()),
  ]);
  for (const response of [list, count]) {
    assert.equal(response.status(), 403);
    assert.equal((await response.json()).dataHeader.resultCode, 'SECURITY_005');
  }
  await notice.waitFor();
  assert.equal(await panel.getByRole('link').count(), 0);
  assert.equal(await page.getByRole('button', { name: '알림 닫기', exact: true }).count(), 0);
  assert.ok(await step.isVisible());
  assert.equal(page.url(), origin + PRACTICE_HREF);
  assert.deepEqual(navigations, []);
  assert.ok(!gateway.traffic.includes(`GET ${API.products}`));
}

test('품절 임박 어드민 알림 브라우저 흐름 (#229)', { timeout: 180_000 }, async (t) => {
  const app = resolve(import.meta.dirname, '../../..');
  const runtime = await mkdtemp(resolve(tmpdir(), 'cf-low-stock-notification-'));
  let browser;
  t.after(async () => {
    try {
      await browser?.close();
    } finally {
      await rm(runtime, { recursive: true, force: true });
    }
  });

  const standalone = resolve(runtime, 'apps/admin');
  await cp(resolve(app, '.next/standalone'), runtime, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !basename(source).startsWith('.env'),
  });
  await cp(resolve(app, '.next/static'), resolve(standalone, '.next/static'), { recursive: true });
  await cp(resolve(app, 'public'), resolve(standalone, 'public'), { recursive: true });
  browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: [
      '--proxy-server=http://127.0.0.1:9',
      `--proxy-bypass-list=<-loopback>;${LOOPBACK}:${port}`,
      '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1',
    ],
  });

  for (const role of ['OWNER', 'ADMIN']) {
    await t.test(`${role}가 실시간 알림을 읽고 재고 상품 선택 화면을 연다`, async (t) => {
      await withConsole(t, standalone, browser, role, [`POST ${API.read}`], verifyLowStock);
    });
  }
  await t.test('잘못된 SSE를 버리고 목록과 읽지 않은 수를 다시 읽는다', async (t) => {
    await withConsole(t, standalone, browser, 'OWNER', [], verifyMalformed);
  });
  await t.test('403 안내를 알림 패널에 표시하고 작업 중인 화면을 유지한다', async (t) => {
    await withConsole(t, standalone, browser, 'CUSTOMER', [], verifyForbidden);
  });
});

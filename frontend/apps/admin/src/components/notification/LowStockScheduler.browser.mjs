// LowStockSchedulerBrowserPostgresTest에서 실행한다. 로컬 실행 방법은 해당 테스트의 주석에 있다.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  COMPLETED_ONBOARDING,
  LOOPBACK,
  NOTIFICATION_API as API,
  adminPort,
  apiResponse,
  envelope,
  launchAdminBrowser,
  notificationRow,
  notificationUi,
  openPractice,
  startAdmin,
} from './low-stock-notification-browser-console.mjs';

const TITLE = '품절 임박 상품 옵션 2개가 새로 생겼습니다. 재고를 확인해 주세요.';
const NOTIFICATION_READS = new Set([API.list, API.unread, API.stream]);
const port = adminPort(3231);
const origin = `http://${LOOPBACK}:${port}`;

async function watchNotificationStream(page) {
  await page.addInitScript((path) => {
    const stream = { connections: 0, heartbeats: 0, data: null, failure: null };
    globalThis.notificationTestStream = stream;
    const nativeFetch = globalThis.fetch;

    // Read a copy of the application's own response. No second stream or injected event.
    async function watch(body) {
      const reader = body.pipeThrough(new TextDecoderStream()).getReader();
      let buffer = '';
      try {
        for (;;) {
          const chunk = await reader.read();
          if (chunk.done) throw new Error('Operations SSE closed before the notification');
          buffer += chunk.value;
          for (let end; (end = /\r?\n\r?\n/.exec(buffer));) {
            const frame = buffer.slice(0, end.index);
            buffer = buffer.slice(end.index + end[0].length);
            if (/^: *heartbeat$/m.test(frame)) stream.heartbeats += 1;
            if (/^event: *notification$/m.test(frame)) {
              stream.data = frame
                .split(/\r?\n/)
                .filter((line) => line.startsWith('data:'))
                .map((line) => line.replace(/^data: ?/, ''))
                .join('\n');
              return;
            }
          }
        }
      } catch (error) {
        stream.failure = error.message;
      } finally {
        void reader.cancel().catch(() => {});
      }
    }

    globalThis.fetch = async (...args) => {
      const response = await nativeFetch(...args);
      if (
        response.url === location.origin + path &&
        response.ok &&
        response.headers.get('content-type')?.startsWith('text/event-stream')
      ) {
        stream.connections += 1;
        if (stream.connections === 1) void watch(response.clone().body);
      }
      return response;
    };
  }, API.stream);
}

async function verifyRoundtrip(t, page) {
  await watchNotificationStream(page);
  let listRequests = 0;
  let streamRequests = 0;
  page.on('request', (request) => {
    if (request.method() !== 'GET') return;
    if (request.url() === origin + API.list) listRequests += 1;
    if (request.url() === origin + API.stream) streamRequests += 1;
  });
  const [stream, list, unread] = await Promise.all([
    apiResponse(page, origin, API.stream),
    apiResponse(page, origin, API.list),
    apiResponse(page, origin, API.unread),
    openPractice(page, origin),
  ]);
  assert.equal(stream.status(), 200);
  assert.match(stream.headers()['content-type'], /^text\/event-stream\b/);
  assert.equal(await stream.request().headerValue('authorization'), null);
  assert.deepEqual((await envelope(list)).contents, []);
  assert.equal((await envelope(unread)).count, 0);

  const { bell, oneUnread, panel } = notificationUi(page);
  const [panelList, panelCount] = await Promise.all([
    apiResponse(page, origin, API.list),
    apiResponse(page, origin, API.unread),
    bell.click(),
  ]);
  assert.deepEqual((await envelope(panelList)).contents, []);
  assert.equal((await envelope(panelCount)).count, 0);
  await panel.getByText('알림이 없습니다.', { exact: true }).waitFor();
  const baselineListRequests = listRequests;
  // Next prefixes its own ": connected". The upstream heartbeat proves Operations registered this stream.
  await page.waitForFunction(() => globalThis.notificationTestStream.heartbeats > 0);
  const readyAt = Date.now();
  t.diagnostic('Operations heartbeat and empty notification panel confirmed');

  const captured = await page.waitForFunction(
    () => {
      const { connections, data, failure } = globalThis.notificationTestStream;
      return connections > 1 || data !== null || failure !== null
        ? { connections, data, failure }
        : null;
    },
    undefined,
    { polling: 100, timeout: 165_000 },
  );
  const { connections, data, failure } = await captured.jsonValue();
  assert.equal(connections, 1, 'Operations sent the notification on the initial stream');
  assert.equal(failure, null);
  const event = JSON.parse(data);
  t.diagnostic('Operations notification received on the initial SSE response');
  assert.match(event.notificationId, /^[1-9]\d*$/);
  assert.equal(event.title, TITLE);
  assert.equal(event.kind.code, 'LOW_STOCK');
  assert.equal(event.severity.code, 'WARNING');
  assert.equal(event.linkPath, '/admin/stocks');
  const eventTime = Date.parse(event.createdAt);
  assert.ok(eventTime >= readyAt, 'Operations created the notification after browser readiness');

  const toast = page.getByRole('button', { name: '알림 닫기', exact: true }).locator('..');
  await toast.getByText(TITLE, { exact: true }).waitFor();
  assert.match(await toast.textContent(), /재고 · 주의/);
  await oneUnread.waitFor();
  const row = notificationRow(page, panel, TITLE);
  await row.waitFor();
  assert.match(await row.textContent(), /읽지 않음 · 재고 · 주의/);
  assert.equal(
    await row.getByRole('link', { name: TITLE, exact: true }).getAttribute('href'),
    '/stocks',
  );
  assert.equal(await row.locator('time').getAttribute('datetime'), event.createdAt);
  assert.equal(streamRequests, 1, 'No reconnect before the notification reached the UI');
  assert.equal(
    listRequests,
    baselineListRequests,
    'The UI received the live event without a list refresh',
  );

  t.diagnostic('Notification is visible in the toast and the inbox');
  await oneUnread.click();
  await panel.waitFor({ state: 'hidden' });
  const [storedList, storedCount] = await Promise.all([
    apiResponse(page, origin, API.list),
    apiResponse(page, origin, API.unread),
    oneUnread.click(),
  ]);
  t.diagnostic('Notification panel reopened and requested the persisted list and count');
  const { contents } = await envelope(storedList);
  assert.equal(contents.length, 1);
  const [stored] = contents;
  assert.equal(stored.notificationId, event.notificationId);
  assert.equal(stored.title, event.title);
  assert.deepEqual(stored.kind, event.kind);
  assert.deepEqual(stored.severity, event.severity);
  assert.equal(stored.linkPath, event.linkPath);
  assert.ok(Math.abs(Date.parse(stored.createdAt) - eventTime) <= 1);
  assert.equal(stored.read, false);
  assert.equal((await envelope(storedCount)).count, 1);
  t.diagnostic(`CF_LOW_STOCK_SCHEDULER_RESULT ${readyAt} ${event.notificationId}`);
}

test(
  '실제 정기 점검의 재고 알림이 어드민 브라우저에 도착한다 (#229)',
  { timeout: 240_000 },
  async (t) => {
    const gatewayOrigin = process.env.GATEWAY_URL ?? '';
    assert.ok(
      /^http:\/\/127\.0\.0\.1:[1-9]\d*$/.test(gatewayOrigin),
      'Set the local Operations GATEWAY_URL',
    );
    const token = process.env.CF_SCHEDULER_BROWSER_TOKEN;
    assert.ok(token, 'Set the test-signed admin token');

    const { standalone, browser } = await launchAdminBrowser(t, port);
    const admin = startAdmin(standalone, port, gatewayOrigin);
    const blocked = [];
    const pageErrors = [];
    let context;
    let page;
    try {
      await admin.ready();
      context = await browser.newContext({ serviceWorkers: 'block' });
      context.setDefaultTimeout(10_000);
      await context.route(/^https?:\/\//, (route) => {
        const request = route.request();
        const url = new URL(request.url());
        const path = url.pathname + url.search;
        const method = request.method();
        if (url.origin === origin) {
          if (method === 'GET' && path === API.onboarding) {
            return route.fulfill({
              json: { dataHeader: { success: true }, dataBody: COMPLETED_ONBOARDING },
            });
          }
          if (method === 'GET' && NOTIFICATION_READS.has(path)) return route.continue();
          const api = url.pathname === '/api' || url.pathname.startsWith('/api/');
          if (!api && (method === 'GET' || method === 'HEAD')) return route.continue();
        }
        blocked.push(`${method} ${url.origin}${path}`);
        return route.abort();
      });
      await context.routeWebSocket('**/*', (route) => {
        blocked.push('WebSocket ' + route.url());
        return route.close();
      });
      await context.addCookies([
        { name: 'cf_admin_at', value: token, url: origin, httpOnly: true, sameSite: 'Lax' },
      ]);
      page = await context.newPage();
      page.on('pageerror', (error) => pageErrors.push(error.message));
      await verifyRoundtrip(t, page);
      assert.deepEqual(pageErrors, [], 'The console raised an unexpected page error');
      assert.deepEqual(blocked, [], 'Chromium attempted an unapproved request');
    } catch (error) {
      t.diagnostic(admin.logs());
      if (blocked.length) t.diagnostic(blocked.join('\n'));
      const ui = await page
        ?.locator('body')
        .ariaSnapshot({ timeout: 1_000 })
        .catch(() => '');
      if (ui) t.diagnostic(ui.slice(0, 3_200));
      throw error;
    } finally {
      try {
        await context?.close();
      } finally {
        await admin.close();
      }
    }
  },
);

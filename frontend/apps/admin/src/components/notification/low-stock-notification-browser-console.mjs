import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { basename, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');

export const LOOPBACK = '127.0.0.1';
export const PRACTICE_HREF = '/practice';
export const NOTIFICATIONS = '/api/v1/admin/notifications';
export const NOTIFICATION_API = {
  list: NOTIFICATIONS + '?page=0&size=20',
  unread: NOTIFICATIONS + '/unread-count',
  stream: NOTIFICATIONS + '/stream',
  onboarding: '/api/v1/admin/onboarding/me',
};

export const COMPLETED_ONBOARDING = {
  tours: [
    ['console', 1],
    ['stocks', 1],
  ].map(([guideKey, guideVersion]) => ({
    guideKey,
    guideVersion,
    status: { code: 'COMPLETED', name: '완료', description: '' },
    currentStep: null,
    finishedAt: '2026-11-23T22:30:00Z',
  })),
  tasks: [],
};

export function adminPort(defaultPort) {
  const port = Number(process.env.CF_LOW_STOCK_NOTIFICATION_PORT ?? defaultPort);
  assert.ok(
    Number.isInteger(port) && port > 0 && port <= 65535,
    'Invalid CF_LOW_STOCK_NOTIFICATION_PORT',
  );
  return port;
}

export function startAdmin(standalone, port, gatewayOrigin) {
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

export function apiResponse(page, origin, path, method = 'GET') {
  return page.waitForResponse(
    (response) => response.url() === origin + path && response.request().method() === method,
  );
}

export async function envelope(response) {
  assert.equal(response.status(), 200, response.url());
  const { dataHeader, dataBody } = await response.json();
  assert.equal(dataHeader.success, true, response.url());
  return dataBody;
}

export function notificationUi(page) {
  return {
    bell: page.getByRole('button', { name: '알림', exact: true }),
    oneUnread: page.getByRole('button', { name: '알림, 읽지 않은 알림 1건', exact: true }),
    panel: page.getByRole('region', { name: '알림', exact: true }),
  };
}

export async function openPractice(page, origin) {
  const doc = await page.goto(origin + PRACTICE_HREF, { waitUntil: 'domcontentloaded' });
  assert.equal(doc.status(), 200);
  const main = page.getByRole('main');
  await main.getByRole('heading', { name: '샘플 주문으로 업무 연습', exact: true }).waitFor();
  assert.doesNotMatch(await page.evaluate(() => document.cookie), /cf_admin_at/);
}

export function notificationRow(page, panel, title) {
  return panel.getByRole('listitem').filter({ has: page.getByText(title, { exact: true }) });
}

export async function launchAdminBrowser(t, port) {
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
    env: { HOME: runtime, TMPDIR: runtime, PATH: process.env.PATH ?? '/usr/bin:/bin' },
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: [
      '--proxy-server=http://127.0.0.1:9',
      `--proxy-bypass-list=<-loopback>;${LOOPBACK}:${port}`,
      '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1',
    ],
  });
  return { standalone, browser };
}

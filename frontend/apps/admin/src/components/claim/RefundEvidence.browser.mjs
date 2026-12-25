// 결제사 밖 환불 근거 두 칸(#879)을 실제 날짜 입력 칸으로 확인한다 — 치다 만 날짜(`badInput`) · Enter · 좁은 화면은 jsdom 으로 볼 수 없다.
// frontend/ 에서 pnpm --filter @cf/admin build 뒤 실행한다. Node 24와 로컬 Chromium이 필요하다.
// driver_dir=$(mktemp -d)
// npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.62.1
// NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//   node --test apps/admin/src/components/claim/RefundEvidence.browser.mjs
// 화면 캡처가 필요하면 CAPTURE_DIR 에 폴더를 준다.

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createServer as createHttpServer } from 'node:http';
import { createRequire } from 'node:module';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { basename, resolve } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const LOOPBACK = '127.0.0.1';
const CLAIM_PATH = '/api/v1/admin/claims/7';
const CONFIRM_PATH = `${CLAIM_PATH}/refund-confirmation`;
const claims = Buffer.from(JSON.stringify({ sub: '91001', role: 'OWNER' })).toString('base64url');
const TOKEN = `synthetic.${claims}.unsigned-fixture`;

const metadata = (code, name) => ({ code, name, description: '' });
const claim = {
  claimId: '7',
  orderId: '2',
  requestedAt: '2026-11-01T00:00:00Z',
  type: metadata('CANCELLATION', '취소'),
  status: metadata('REFUND_FAILED', '환불 실패'),
  expectedRefund: { amount: 12400, currency: 'KRW' },
  items: [],
  recovery: {
    situation: metadata('REFUND_REJECTED', '환불 거절'),
    nextAutomaticAttemptAt: null,
    retryable: false,
    refundConfirmable: true,
    completable: false,
    cancellationRejectable: false,
    lastDecision: null,
    version: 4,
  },
  refundConfirmation: null,
  returnApproval: null,
  returnDecision: null,
};
const recorded = {
  ...claim,
  status: metadata('REFUNDED', '환불 완료'),
  recovery: { ...claim.recovery, refundConfirmable: false, version: 5 },
  refundConfirmation: {
    outcome: metadata('RECORDED', '기록 완료'),
    channel: metadata('OFF_PG', '결제사 밖 환불'),
    pgReconciled: false,
  },
};

/** 확정 POST 는 처음에 503 `ORDER_063`, 그다음 성공으로 답한다 */
async function startGateway() {
  const confirmations = [];
  const unexpected = [];
  const server = createHttpServer(async (req, res) => {
    const respond = (status, dataBody = null, resultCode = null) => {
      res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
      res.end(
        JSON.stringify({
          dataHeader: { success: status < 400, resultCode, resultMessage: null, fieldErrors: null },
          dataBody,
        }),
      );
    };
    // Chromium 프로세스의 백그라운드 연결은 중계 없이 거절한다
    if (!req.url?.startsWith('/')) return respond(403);
    const { pathname } = new URL(req.url, 'http://127.0.0.1');
    if (pathname === '/actuator/health') {
      res.writeHead(200, { 'content-type': 'application/json' });
      return res.end(JSON.stringify({ status: 'UP' }));
    }
    const target = `${req.method} ${pathname}`;
    if (req.headers.authorization !== `Bearer ${TOKEN}`) {
      unexpected.push(`${target}: 인증 없음`);
      return respond(401);
    }
    switch (target) {
      case `GET ${CLAIM_PATH}`:
        return respond(200, claim);
      case `POST ${CONFIRM_PATH}`: {
        let body = '';
        for await (const chunk of req) body += chunk;
        confirmations.push(body);
        return confirmations.length === 1
          ? respond(503, null, 'ORDER_063')
          : respond(200, recorded);
      }
      case 'GET /api/v1/admin/onboarding/me':
        return respond(200, {
          tours: ['console', 'claim-detail'].map((guideKey) => ({
            guideKey,
            guideVersion: 1,
            status: { code: 'COMPLETED', name: '완료' },
            currentStep: null,
            finishedAt: '2026-01-02T01:05:00Z',
          })),
          tasks: [],
        });
      case 'GET /api/v1/admin/notifications/unread-count':
        return respond(200, { count: 0 });
      case 'GET /api/v1/admin/notifications':
        return respond(200, { contents: [], page: 0, size: 20, totalElements: 0, totalPages: 0 });
      case 'GET /api/v1/admin/notifications/stream':
        res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-store' });
        return res.write(': synthetic heartbeat\n\n');
      default:
        unexpected.push(target);
        return respond(500);
    }
  });
  server.on('connect', (_request, socket) => socket.destroy());
  server.listen(0, LOOPBACK);
  await once(server, 'listening');
  return {
    origin: `http://${LOOPBACK}:${server.address().port}`,
    confirmations,
    unexpected,
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}

async function startAdmin(t, gatewayOrigin) {
  const runtime = await mkdtemp(resolve(tmpdir(), 'cf-refund-evidence-'));
  let stop;
  t.after(async () => {
    try {
      await stop?.();
    } finally {
      await rm(runtime, { recursive: true, force: true });
    }
  });
  const app = resolve(import.meta.dirname, '../../..');
  const standalone = resolve(runtime, 'apps/admin');
  await cp(resolve(app, '.next/standalone'), runtime, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !basename(source).startsWith('.env'),
  });
  await cp(resolve(app, '.next/static'), resolve(standalone, '.next/static'), { recursive: true });
  await cp(resolve(app, 'public'), resolve(standalone, 'public'), { recursive: true });

  const probe = createServer().listen(0, LOOPBACK);
  await once(probe, 'listening');
  const { port } = probe.address();
  const released = once(probe, 'close');
  probe.close();
  await released;
  const origin = `http://${LOOPBACK}:${port}`;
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
  const ready = Promise.withResolvers();
  let logs = '';
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (chunk) => {
      logs = (logs + chunk).slice(-8_000);
      if (logs.includes(origin) && logs.includes('Ready in')) ready.resolve();
    });
  }
  child.once('error', ready.reject);
  const closed = new Promise((done) => {
    child.once('close', (code, signal) => {
      ready.reject(new Error(`Next exited (${code ?? signal})\n${logs}`));
      done();
    });
  });
  stop = async () => {
    child.kill('SIGTERM');
    await Promise.race([closed, delay(5_000, null, { ref: false })]);
    if (child.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
    await closed;
  };
  await Promise.race([
    ready.promise,
    delay(30_000, null, { ref: false }).then(() => assert.fail(`Next startup timed out\n${logs}`)),
  ]);
  return origin;
}

test('#879 결제사 밖 환불 근거의 실제 입력', { timeout: 120_000 }, async (t) => {
  const gateway = await startGateway();
  t.after(() => gateway.close());
  const origin = await startAdmin(t, gateway.origin);
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    // 날짜 칸의 순서는 브라우저 UI 언어를 따른다 — 월 · 일 · 연으로 고정하고 친다.
    env: { ...process.env, LANGUAGE: 'en_US' },
    // 앱의 정확한 루프백 주소 이외에는 전달하지 않는 합성 게이트웨이가 받는다.
    proxy: { server: gateway.origin, bypass: '<-loopback>,' + origin },
  });
  t.after(() => browser.close());
  const context = await browser.newContext({
    locale: 'ko-KR',
    serviceWorkers: 'block',
    viewport: { width: 1280, height: 1000 },
  });
  context.setDefaultTimeout(10_000);
  await context.route(/^https?:\/\//, (route) =>
    new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
  );
  await context.addCookies([
    { name: 'cf_admin_at', value: TOKEN, url: origin, httpOnly: true, sameSite: 'Lax' },
  ]);
  const page = await context.newPage();
  const consoleTexts = [];
  page.on('console', (message) => consoleTexts.push(message.text()));
  const capture = async (name) => {
    if (process.env.CAPTURE_DIR)
      await page
        .getByRole('main')
        .screenshot({ path: resolve(process.env.CAPTURE_DIR, `879-fe-${name}.png`) });
  };

  await page.goto(`${origin}/claims/7`, { waitUntil: 'domcontentloaded' });
  const main = page.getByRole('main');
  await main.getByRole('button', { name: '환불 완료로 확정', exact: true }).click();
  const date = main.getByLabel('환불일', { exact: true });
  const reference = main.getByLabel('이체 확인번호', { exact: true });
  const confirm = main.getByRole('button', { name: '환불 완료로 확정 확인', exact: true });
  await main.getByLabel('결제사 관리 화면에서 환불').check();
  assert.equal(await date.count(), 0);
  await main.getByLabel('결제사 밖에서 환불 (계좌 송금 등)').check();
  await main.getByLabel('처리 사유 (필수)').fill('합성 송금 내역 확인');

  await t.test('치다 만 날짜는 값이 비어 있어도 근거 없이 보내지 않는다', async () => {
    await date.focus();
    await page.keyboard.type('11');
    assert.deepEqual(await date.evaluate((el) => [el.value, el.validity.badInput]), ['', true]);
    await confirm.click();
    await main.getByText('환불일을 실제 날짜(연-월-일)로 끝까지 적어 주세요.').waitFor();
    assert.equal(await date.getAttribute('aria-invalid'), 'true');
    assert.ok(await date.evaluate((el) => el === document.activeElement));
    assert.deepEqual(gateway.confirmations, []);
    await capture('incomplete-date');
  });

  await t.test('두 칸의 Enter 로는 보내지 않는다', async () => {
    await date.focus();
    await page.keyboard.type('11022026');
    assert.equal(await date.inputValue(), '2026-11-02');
    await page.keyboard.press('Enter');
    await reference.click();
    await page.keyboard.type('TEST-0001');
    await page.keyboard.press('Enter');
    await delay(500);
    assert.deepEqual(gateway.confirmations, []);
    assert.equal(page.url(), `${origin}/claims/7`);
    assert.equal(await confirm.innerText(), '환불 완료로 확정 확인');
  });

  await t.test('좁은 화면에서 두 칸과 버튼이 화면 안에 놓인다', async () => {
    await page.setViewportSize({ width: 360, height: 800 });
    for (const target of [date, reference, confirm]) {
      await target.scrollIntoViewIfNeeded();
      const box = await target.boundingBox();
      assert.ok(box.x >= 0 && box.x + box.width <= 360, `화면 밖 ${JSON.stringify(box)}`);
    }
    const reasonBox = await main.getByLabel('처리 사유 (필수)').boundingBox();
    assert.equal((await reference.boundingBox()).width, reasonBox.width);
    assert.ok(
      await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth),
      '가로 스크롤이 생겼습니다.',
    );
    await capture('narrow');
  });

  await t.test('확정 버튼은 두 칸을 함께 보내고 확인 불가 뒤에는 같은 본문을 보낸다', async () => {
    await confirm.click();
    await main.getByText('환불일과 이체 확인번호를 적었다면 그대로 두세요.').waitFor();
    assert.equal(await date.inputValue(), '2026-11-02');
    assert.equal(await reference.inputValue(), 'TEST-0001');
    await confirm.click();
    await main.getByText(/^결제사 대조 없이 기록했습니다\. 환불 완료로 기록했습니다\./).waitFor();
    const body =
      '{"expectedVersion":4,"reason":"합성 송금 내역 확인","channel":"OFF_PG","refundedOn":"2026-11-02","transferReference":"TEST-0001"}';
    assert.deepEqual(gateway.confirmations, [body, body]);
  });

  const stored = await page.evaluate(() =>
    JSON.stringify([{ ...localStorage }, { ...sessionStorage }]),
  );
  for (const text of [stored, page.url(), ...consoleTexts]) assert.ok(!text.includes('TEST-0001'));
  assert.deepEqual(gateway.unexpected, [], '합성 게이트웨이의 요청 허용 목록을 벗어났습니다.');
});

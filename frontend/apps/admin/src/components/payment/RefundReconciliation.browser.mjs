// frontend/ 에서 pnpm --filter @cf/admin build 뒤 실행한다. Node 24와 로컬 Chromium이 필요하다.
// driver_dir=$(mktemp -d)
// npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.62.1
// NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//   node --test apps/admin/src/components/payment/RefundReconciliation.browser.mjs

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { basename, resolve } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  FIRST_PENDING,
  LOOPBACK,
  PAGE_PATH,
  PERMANENT,
  READ_PATH,
  startReconciliationGateway,
  UNLINKED,
} from './refund-reconciliation-browser-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const allView = '전체 미해결';
const permanentView = '영구 불일치';
const permanentPath = `${PAGE_PATH}?view=permanent`;
const nextPagePath = `${PAGE_PATH}?page=1&view=permanent`;
const forbidden = '이 기능을 사용할 권한이 없습니다.';

async function startAdmin(t, gatewayOrigin) {
  const runtime = await mkdtemp(resolve(tmpdir(), 'cf-refund-reconciliation-'));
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
  const health = await fetch(`${origin}/api/health`, { signal: AbortSignal.timeout(10_000) });
  assert.equal(health.status, 200);
  assert.deepEqual(await health.json(), { app: 'UP', gateway: 'UP' });
  return origin;
}

async function expectRead(page, origin, pageNumber, status = 200) {
  const response = await page.waitForResponse(
    (response) =>
      response.url() === `${origin}${READ_PATH}?page=${pageNumber}&size=20` &&
      response.request().method() === 'GET',
  );
  assert.equal(response.status(), status);
  return response;
}

async function expectDocument(page, origin, path) {
  const url = origin + path;
  const response = await page.goto(url, { waitUntil: 'domcontentloaded' });
  assert.equal(response?.status(), 200);
  assert.equal(page.url(), url);
}

async function assertNoObservations(main) {
  assert.equal(await main.getByRole('table').count(), 0);
  assert.equal(await main.getByRole('navigation', { name: '현재 페이지 분류' }).count(), 0);
  const text = await main.innerText();
  for (const item of [PERMANENT, UNLINKED, FIRST_PENDING]) {
    assert.ok(!text.includes(item.claimId));
    assert.ok(!text.includes(item.paymentId));
    assert.ok(!text.includes(item.reason.description));
  }
}

test('#910 수동 환불 대사의 실제 어드민 읽기 경계', { timeout: 120_000 }, async (t) => {
  const gateway = await startReconciliationGateway();
  t.after(() => gateway.close());
  const origin = await startAdmin(t, gateway.origin);
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    // 앱의 정확한 루프백 주소 이외에는 전달하지 않는 합성 게이트웨이가 받는다.
    proxy: { server: gateway.origin, bypass: '<-loopback>,' + origin },
  });
  t.after(() => browser.close());

  async function withSession(session, run) {
    const blocked = [];
    const browserReads = [];
    const context = await browser.newContext({ serviceWorkers: 'block' });
    try {
      context.setDefaultTimeout(10_000);
      context.on('request', (request) => {
        const { origin: requestOrigin, pathname, search } = new URL(request.url());
        if (requestOrigin !== origin || request.method() !== 'GET') {
          blocked.push(`${request.method()} ${requestOrigin}${pathname}`);
        }
        if (pathname === READ_PATH) browserReads.push(search);
      });
      await context.route(/^https?:\/\//, (route) => {
        const request = route.request();
        const url = new URL(request.url());
        if (url.origin === origin && request.method() === 'GET') return route.continue();
        return route.abort();
      });
      await context.routeWebSocket('**/*', (route) => {
        blocked.push(`WebSocket ${new URL(route.url()).pathname}`);
        return route.close();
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
      await run(await context.newPage());
    } finally {
      await context.close();
    }
    assert.deepEqual(blocked, [], '브라우저는 로컬 어드민으로 GET만 보내야 합니다.');
    assert.deepEqual(
      browserReads,
      session.reads.map(({ page }) => `?page=${page}&size=20`),
      '대사 요청은 브라우저와 게이트웨이의 관측이 일치해야 합니다.',
    );
  }

  await t.test('대표가 분류·페이지·주소를 바꿔도 대사는 GET과 상세 링크만 사용한다', async () => {
    const session = gateway.createSession('OWNER');
    await withSession(session, async (page) => {
      await Promise.all([expectRead(page, origin, 0), expectDocument(page, origin, PAGE_PATH)]);
      const main = page.getByRole('main');
      await main.getByRole('heading', { name: '수동 환불 대사', exact: true }).waitFor();
      const table = main.getByRole('table', { name: '수동 환불 대사 목록' });
      const classification = main.getByRole('navigation', { name: '현재 페이지 분류' });
      const pages = main.getByRole('navigation', { name: '페이지', exact: true });
      const status = main.getByRole('status');
      const permanentRow = table.getByRole('row').filter({ hasText: PERMANENT.paymentId });
      const unlinkedRow = table.getByRole('row').filter({ hasText: UNLINKED.paymentId });

      await table.getByText(FIRST_PENDING.claimId, { exact: true }).waitFor();
      assert.equal(
        await classification.getByRole('link', { name: allView }).getAttribute('aria-current'),
        'page',
      );
      assert.equal(await status.innerText(), '전체 미해결 21건');
      await permanentRow.getByText(permanentView, { exact: true }).waitFor();
      await permanentRow.getByText(PERMANENT.reason.description, { exact: true }).waitFor();
      assert.equal(
        await permanentRow.getByRole('link', { name: PERMANENT.claimId }).getAttribute('href'),
        '/claims/' + PERMANENT.claimId,
      );
      assert.equal(
        await permanentRow.getByRole('link', { name: PERMANENT.orderId }).getAttribute('href'),
        '/orders/' + PERMANENT.orderId,
      );
      await unlinkedRow.getByText('먼저 확인', { exact: true }).waitFor();
      assert.equal(await unlinkedRow.getByRole('link').count(), 0);
      assert.equal(await main.getByRole('button').count(), 0);

      await classification.getByRole('link', { name: permanentView, exact: true }).press('Enter');
      await page.waitForURL(origin + permanentPath);
      await status.getByText('이 페이지의 영구 불일치 1건', { exact: true }).waitFor();
      assert.match(await status.innerText(), /전체 미해결 21건/);
      assert.equal(await table.locator('tbody tr').count(), 1);
      assert.equal(await permanentRow.count(), 1);
      assert.equal(await unlinkedRow.count(), 0);
      assert.equal(await main.getByRole('button').count(), 0);

      await Promise.all([
        expectRead(page, origin, 1),
        pages.getByRole('link', { name: '다음', exact: true }).click(),
      ]);
      await page.waitForURL(origin + nextPagePath);
      await status.getByText('이 페이지에 영구 불일치 관측이 없습니다.', { exact: true }).waitFor();
      assert.match(await status.innerText(), /전체 미해결 21건/);
      assert.equal(await table.count(), 0);

      await Promise.all([expectRead(page, origin, 0), page.goBack()]);
      await page.waitForURL(origin + permanentPath);
      await permanentRow.waitFor();

      const [, document] = await Promise.all([
        expectRead(page, origin, 0),
        page.reload({ waitUntil: 'domcontentloaded' }),
      ]);
      assert.equal(document?.status(), 200);
      assert.equal(page.url(), origin + permanentPath);
      await status.getByText('이 페이지의 영구 불일치 1건', { exact: true }).waitFor();
      assert.equal(await table.locator('tbody tr').count(), 1);
    });
    assert.deepEqual(
      session.reads,
      [0, 1, 0, 0].map((page) => ({ method: 'GET', page, status: 200 })),
    );
  });

  await t.test(
    '정산 조회 권한이 없는 매니저는 메뉴와 관측이 없고 대사 요청을 보내지 않는다',
    async () => {
      const session = gateway.createSession('MANAGER');
      await withSession(session, async (page) => {
        await expectDocument(page, origin, permanentPath);
        const main = page.getByRole('main');
        const notice = main.getByRole('status').filter({ hasText: forbidden });
        // 브라우저에서 원래 주소를 복원한 링크로 하이드레이션이 끝났음을 확인한다.
        await notice
          .locator(`a[href="/login?next=${encodeURIComponent(permanentPath)}"]`)
          .waitFor();
        assert.equal(
          await page.getByRole('link', { name: '수동 환불 대사', exact: true }).count(),
          0,
        );
        assert.equal(
          await main.getByRole('heading', { name: '수동 환불 대사', exact: true }).count(),
          0,
        );
        await assertNoObservations(main);
      });
      assert.deepEqual(session.reads, []);
    },
  );

  await t.test('메뉴가 보이는 세션도 합성 서버의 403 뒤 관측을 표시하지 않는다', async () => {
    const session = gateway.createSession('OWNER', false);
    await withSession(session, async (page) => {
      const [denied] = await Promise.all([
        expectRead(page, origin, 0, 403),
        expectDocument(page, origin, permanentPath),
      ]);
      const { dataHeader, dataBody } = await denied.json();
      assert.equal(dataHeader.resultCode, 'SECURITY_005');
      assert.equal(dataBody, null);
      await page.getByRole('link', { name: '수동 환불 대사', exact: true }).waitFor();
      const main = page.getByRole('main');
      await main.getByRole('status').getByText(forbidden, { exact: true }).waitFor();
      assert.equal(page.url(), origin + permanentPath);
      assert.equal(await main.getByRole('button', { name: '다시 불러오기' }).count(), 0);
      await assertNoObservations(main);
    });
    assert.deepEqual(session.reads, [{ method: 'GET', page: 0, status: 403 }]);
  });

  await t.test('빈 목록과 조회 실패, 영구 불일치를 구분하고 최신 응답을 표시한다', async () => {
    // 마지막 빈 응답에는 이 관측이 사라진 이유나 주문의 최종 상태가 없다.
    const session = gateway.createSession('OWNER', true, [
      { status: 200, items: [] },
      { status: 200, items: [PERMANENT] },
      { status: 503 },
      { status: 200, items: [PERMANENT] },
      { status: 200, items: [] },
    ]);
    await withSession(session, async (page) => {
      const main = page.getByRole('main');
      const empty = main.getByText(
        '저장된 미해결 관측이 없습니다. 수집이 시작되지 않았거나 중단된 경우에도 비어 있을 수 있습니다.',
        { exact: true },
      );
      const alert = main.getByRole('alert');
      const reload = () => page.reload({ waitUntil: 'domcontentloaded' });
      const row = main.getByRole('row').filter({
        hasText: PERMANENT.paymentId,
        has: page.getByRole('link', { name: PERMANENT.claimId, exact: true }),
      });

      await Promise.all([expectRead(page, origin, 0), expectDocument(page, origin, PAGE_PATH)]);
      await empty.waitFor();
      await assertNoObservations(main);
      assert.equal(await alert.count(), 0);

      await Promise.all([expectRead(page, origin, 0), reload()]);
      await row.getByText(permanentView, { exact: true }).waitFor();

      const [unavailable] = await Promise.all([expectRead(page, origin, 0, 503), reload()]);
      const { dataHeader, dataBody } = await unavailable.json();
      assert.equal(dataHeader.resultCode, 'ORDER_064');
      assert.equal(dataBody, null);
      await alert.getByText('불러오지 못했습니다. 잠시 후 다시 시도해 주세요.').waitFor();
      assert.equal(await empty.count(), 0);
      await assertNoObservations(main);

      const retry = alert.getByRole('button', { name: '다시 불러오기', exact: true });
      await Promise.all([expectRead(page, origin, 0), retry.click()]);
      await row.getByText(PERMANENT.reason.name, { exact: true }).waitFor();
      await row.getByText(PERMANENT.reason.description, { exact: true }).waitFor();
      assert.equal(await row.getByText(permanentView, { exact: true }).count(), 1);
      assert.equal(await alert.count(), 0);
      assert.equal(await empty.count(), 0);
      assert.equal(await main.getByRole('button').count(), 0);

      await Promise.all([expectRead(page, origin, 0), reload()]);
      await empty.waitFor();
      await assertNoObservations(main);
      assert.equal(await alert.count(), 0);
      assert.equal(await main.getByRole('button').count(), 0);
    });
    assert.deepEqual(
      session.reads,
      [200, 200, 503, 200, 200].map((status) => ({ method: 'GET', page: 0, status })),
    );
  });

  assert.deepEqual(gateway.unexpected, [], '합성 게이트웨이의 요청 허용 목록을 벗어났습니다.');
});

// Node 24, 프런트엔드 pnpm 설치, Chromium과 NODE_PATH로 제공하는 playwright-core가 필요하다.
// BFCache 시험 준비는 frontend/에서 pnpm --filter @cf/admin build를 실행한다.
// 저장소 루트에서 CHROMIUM_PATH=/usr/bin/chromium node --test frontend/apps/admin/src/components/assistant/AssistantQuestionResult.browser.mjs

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { createServer, request as httpRequest } from 'node:http';
import { createRequire } from 'node:module';
import { resolve } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const LOOPBACK = '127.0.0.1';
const ID = '9250000000000001';
const PAGE = '/assistant/questions/' + ID;
const API = '/api/v1/admin' + PAGE;
// 홈의 확인할 일 건수 조회. 이 시험이 세는 질문 요청이 아니다.
const HOME_FINDING_COUNT = '/api/v1/admin/assistant/findings?status=OPEN&page=0&size=1';
const isAssistantRequest = (path) =>
  Boolean(path?.startsWith('/api/v1/admin/assistant')) && path !== HOME_FINDING_COUNT;
const heading = '운영 비서 질문 결과';
const forbidden = '이 기능을 사용할 권한이 없습니다.';
const unavailable = '질문 결과를 불러오지 못했습니다. 잠시 후 다시 조회해 주세요.';
const notFound = '질문 결과를 찾을 수 없습니다.';
const meta = (code) => ({ code, name: '', description: '' });
const token = (role, sub = '501') =>
  'eyJhbGciOiJIUzI1NiJ9.' +
  Buffer.from(JSON.stringify({ sub, role })).toString('base64url') +
  '.synthetic';
const zero = { amount: 0, currency: 'KRW' };
const result = {
  questionId: ID,
  status: meta('SUCCEEDED'),
  retryScheduledAt: null,
  source: {
    jobId: '9250000000000002',
    periodType: meta('DAILY'),
    startDate: '2026-11-29',
    endDate: '2026-11-29',
    zone: 'Asia/Seoul',
    currency: 'KRW',
    status: meta('SUCCEEDED'),
    retryScheduledAt: null,
    evidence: {
      status: meta('AVAILABLE'),
      reportId: '9250000000000003',
      generatedAt: '2026-11-30T00:00:00Z',
      dailyNetSales: [{ date: '2026-11-29', netSales: zero }],
      periodNetSales: zero,
    },
  },
};
const errorCodes = {
  403: 'SECURITY_005',
  404: 'OPERATIONS_ASSISTANT_001',
  503: 'OPERATIONS_ASSISTANT_501',
};

async function startAdmin(t, gatewayUrl, { production = false } = {}) {
  const child = spawn(
    process.execPath,
    [
      require.resolve('next/dist/bin/next'),
      production ? 'start' : 'dev',
      '-H',
      LOOPBACK,
      '-p',
      '0',
    ],
    {
      cwd: resolve(import.meta.dirname, '../../..'),
      env: {
        ...process.env,
        GATEWAY_URL: gatewayUrl,
        NEXT_TELEMETRY_DISABLED: '1',
        FORCE_COLOR: '0',
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    },
  );
  const ready = Promise.withResolvers();
  const closed = once(child, 'exit');
  t.after(async () => {
    if (child.exitCode === null && child.signalCode === null) child.kill('SIGTERM');
    await closed;
  });
  let logs = '';
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (chunk) => {
      logs = (logs + chunk).slice(-8000);
      const origin = /Local:\s+(http:\/\/127\.0\.0\.1:\d+)/.exec(logs)?.[1];
      if (origin && logs.includes('Ready in')) ready.resolve(origin);
    });
  }
  closed.then(() => ready.reject(new Error(logs)), ready.reject);
  return Promise.race([
    ready.promise,
    delay(30_000, null, { ref: false }).then(() => assert.fail(logs)),
  ]);
}

async function cacheableQuestionDocument(t, adminOrigin) {
  const proxy = createServer((request, response) => {
    const upstream = httpRequest(
      adminOrigin + request.url,
      { method: request.method, headers: request.headers },
      (adminResponse) => {
        // Only the test's HTML document is eligible for BFCache. Forward
        // the actual Next/BFF GET and its no-store response unchanged.
        const headers = { ...adminResponse.headers };
        if (request.url === PAGE && headers['content-type']?.startsWith('text/html')) {
          headers['cache-control'] = 'private, max-age=0';
        }
        response.writeHead(adminResponse.statusCode, headers);
        adminResponse.pipe(response);
      },
    );
    upstream.on('error', () => response.destroy());
    response.on('close', () => upstream.destroy());
    request.pipe(upstream);
  });
  proxy.listen(0, LOOPBACK);
  await once(proxy, 'listening');
  t.after(() => {
    proxy.closeAllConnections();
    proxy.close();
  });
  return `http://${LOOPBACK}:${proxy.address().port}`;
}

async function startBrowserFixture(t, server, { backForwardCache = false } = {}) {
  server.listen(0, LOOPBACK);
  await once(server, 'listening');
  t.after(() => {
    server.closeAllConnections();
    server.close();
  });
  const gateway = `http://${LOOPBACK}:${server.address().port}`;
  const adminOrigin = await startAdmin(t, gateway, { production: backForwardCache });
  const origin = backForwardCache ? await cacheableQuestionDocument(t, adminOrigin) : adminOrigin;
  const away = `http://fixture-away.test:${server.address().port}/away`;
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    ignoreDefaultArgs: backForwardCache ? ['--disable-back-forward-cache'] : undefined,
    args: [
      '--no-proxy-server',
      '--host-resolver-rules=MAP fixture-away.test 127.0.0.1, MAP * ~NOTFOUND, EXCLUDE 127.0.0.1',
    ],
  });
  t.after(() => browser.close());

  async function withPage(role, run) {
    const context = await browser.newContext({ serviceWorkers: 'block' });
    try {
      context.setDefaultTimeout(20_000);
      // Keep the console's first-use overlay out of the tested route.
      await context.addInitScript(() =>
        localStorage.setItem('cf_admin_tour_seen', '["console-v1"]'),
      );
      await context.route(/^https?:\/\//, (route) => {
        const url = new URL(route.request().url());
        return url.origin === origin || (backForwardCache && url.href === away)
          ? route.continue()
          : route.abort();
      });
      if (role)
        await context.addCookies([
          { name: 'cf_admin_at', value: token(role), url: origin, httpOnly: true },
        ]);
      await run(await context.newPage());
    } finally {
      await context.close();
    }
  }

  return { origin, away, withPage };
}

test(
  '질문 단건 결과의 어드민 진입 보호와 실제 Next/BFF 재조회',
  { timeout: 120_000 },
  async (t) => {
    const requests = [];
    let nextStatus = 200;
    let nextResult = result;
    let replyGate;
    const server = createServer(async (request, response) => {
      let status = 404;
      if (isAssistantRequest(request.url)) {
        const cookieBearer = request.headers.authorization;
        const operator = ['501', '502'].find(
          (id) => cookieBearer === 'Bearer ' + token('MANAGER', id),
        );
        requests.push({ path: request.url, method: request.method, operator });
        if (request.url === API && request.method === 'GET' && operator === '501') {
          status = nextStatus;
          if (replyGate) await replyGate;
        }
      }
      response.writeHead(status, {
        'content-type': 'application/json',
        'cache-control': 'no-store',
      });
      response.end(
        JSON.stringify({
          dataHeader: { success: status === 200, resultCode: errorCodes[status] },
          dataBody: status === 200 ? nextResult : null,
        }),
      );
    });
    const { origin, withPage } = await startBrowserFixture(t, server);

    await t.test('비로그인과 권한 없는 역할, 잘못된 ID는 질문 조회에 도달하지 않는다', async () => {
      await withPage(null, async (page) => {
        await page.goto(origin + PAGE);
        const url = new URL(page.url());
        assert.equal(url.pathname, '/login');
        assert.equal(url.searchParams.get('next'), PAGE);
        assert.equal(await page.getByRole('heading', { name: heading }).count(), 0);
      });
      await withPage('STAFF', async (page) => {
        await page.goto(origin + PAGE);
        await page.getByText(forbidden, { exact: true }).waitFor();
        assert.equal(await page.getByRole('heading', { name: heading }).count(), 0);
      });
      await withPage('MANAGER', async (page) => {
        await page.goto(origin + '/assistant/questions/0925');
        await page.getByText(notFound, { exact: true }).waitFor();
        assert.equal(await page.getByRole('button', { name: '다시 조회', exact: true }).count(), 0);
      });
      assert.deepEqual(requests, []);
    });

    await t.test(
      '403·404·503에서 근거를 숨기고 같은 발급 ID를 재조회하며 운영자 전환을 격리한다',
      async () => {
        await withPage('MANAGER', async (page) => {
          const main = page.getByRole('main');
          const table = main.getByRole('table', { name: '확인된 일별 순매출' });
          const reload = main.getByRole('button', { name: '다시 조회', exact: true });
          async function request(status, action) {
            nextStatus = status;
            const [response] = await Promise.all([
              page.waitForResponse((response) => response.url() === origin + API),
              action(),
            ]);
            assert.equal(response.status(), status);
            assert.match(response.headers()['cache-control'], /no-store/);
          }

          await request(200, () => page.goto(origin + PAGE));
          await table.getByRole('cell', { name: '0원', exact: true }).waitFor();
          await reload.focus();
          for (const [status, notice] of [
            [403, forbidden],
            [404, notFound],
            [503, unavailable],
          ]) {
            await request(status, () => reload.press('Enter'));
            assert.equal(
              await reload.evaluate((button) => button === document.activeElement),
              true,
            );
            await main.getByText(notice, { exact: true }).waitFor();
            assert.equal(await table.count(), 0);
            assert.equal(page.url(), origin + PAGE);
          }
          await request(200, () => reload.press('Enter'));
          await table.getByRole('cell', { name: '0원', exact: true }).waitFor();

          // Drive the visibility boundary deterministically in headless Chromium.
          const setVisibility = (state) =>
            page.evaluate((value) => {
              Object.defineProperty(document, 'visibilityState', { value, configurable: true });
              document.dispatchEvent(new Event('visibilitychange'));
            }, state);
          await setVisibility('hidden');
          await table.waitFor({ state: 'detached' });
          const otherTab = await page.context().newPage();
          await otherTab
            .context()
            .addCookies([
              { name: 'cf_admin_at', value: token('MANAGER', '502'), url: origin, httpOnly: true },
            ]);
          await request(404, () => setVisibility('visible'));
          await main.getByText(notFound, { exact: true }).waitFor();
          assert.equal(await table.count(), 0);
        });
        assert.deepEqual(
          requests,
          ['501', '501', '501', '501', '501', '502'].map((operator) => ({
            path: API,
            method: 'GET',
            operator,
          })),
        );
      },
    );

    await t.test(
      '발급 ID 제출과 조회 실패 후 재시도에서 초점·라이브 상태·중복 조회를 확인한다',
      async () => {
        const started = requests.length;
        nextStatus = 200;
        nextResult = { ...result, status: meta('CANCELLED'), source: null };

        const expectedRead = { path: API, method: 'GET', operator: '501' };

        await withPage('MANAGER', async (page) => {
          const navigationStarted = Promise.withResolvers();
          const openResult = Promise.withResolvers();
          const initialRead = Promise.withResolvers();
          const retryRead = Promise.withResolvers();
          let navigations = 0;
          const browserMethods = [];
          await page.route(
            (url) => url.pathname === PAGE && url.searchParams.has('_rsc'),
            async (route) => {
              navigations++;
              navigationStarted.resolve();
              await openResult.promise;
              await route.continue();
            },
          );
          page.on('request', (request) => {
            if (new URL(request.url()).pathname.startsWith('/api/v1/admin/assistant')) {
              browserMethods.push(request.method());
            }
          });

          try {
            await page.goto(origin);
            const form = page.getByRole('form', { name: '기존 질문 결과 조회' });
            const input = form.getByRole('textbox', { name: '발급된 질문 ID' });
            const submit = form.getByRole('button', { name: '기존 질문 결과 조회' });
            const lookupStatus = form.getByRole('status');
            await input.fill('0' + ID);
            await page.keyboard.press('Tab');
            assert.equal(
              await submit.evaluate((button) => button === document.activeElement),
              true,
            );
            await input.evaluate((field) => {
              field.addEventListener(
                'focus',
                () => {
                  const id = field.getAttribute('aria-describedby');
                  field.dataset.errorAtFocus = id ? document.getElementById(id)?.textContent : '';
                },
                { once: true },
              );
            });
            await page.keyboard.press('Enter');
            const validation = form.getByRole('alert');
            await validation.getByText('발급된 숫자 형식의 질문 ID를 입력해 주세요.').waitFor();
            assert.equal(await input.evaluate((field) => field === document.activeElement), true);
            assert.equal(await input.getAttribute('aria-invalid'), 'true');
            assert.equal(
              await input.getAttribute('data-error-at-focus'),
              await validation.textContent(),
            );
            assert.equal(
              await input.getAttribute('aria-describedby'),
              await validation.getAttribute('id'),
            );
            assert.deepEqual(browserMethods, []);

            await input.fill(ID);
            assert.equal(await input.getAttribute('aria-invalid'), null);
            await page.keyboard.press('Tab');
            const lookupNode = await lookupStatus.elementHandle();
            replyGate = initialRead.promise;
            await page.keyboard.press('Enter');
            await Promise.race([
              navigationStarted.promise,
              delay(20_000, null, { ref: false }).then(() =>
                assert.fail('질문 결과 이동 요청이 없습니다.'),
              ),
            ]);
            await lookupStatus
              .getByText('질문 결과 화면을 여는 중입니다.', { exact: true })
              .waitFor();
            assert.equal(
              await lookupStatus.evaluate((node, original) => node === original, lookupNode),
              true,
            );
            assert.equal(await submit.getAttribute('aria-disabled'), 'true');
            assert.equal(
              await submit.evaluate((button) => button === document.activeElement),
              true,
            );
            await page.keyboard.press('Enter');
            await page.keyboard.press('Space');
            assert.equal(navigations, 1);
            assert.deepEqual(browserMethods, []);

            openResult.resolve();
            await page.waitForURL(origin + PAGE);
            const main = page.getByRole('main');
            const reload = main.getByRole('button', { name: '다시 조회', exact: true });
            const status = main.locator('[role="status"][id]');
            const alert = main.getByRole('alert');
            await status.getByText('질문 결과를 불러오는 중…', { exact: true }).waitFor();
            const statusNode = await status.elementHandle();
            const alertNode = await alert.elementHandle();
            assert.equal(await status.getAttribute('aria-atomic'), 'true');
            assert.equal(
              await reload.getAttribute('aria-describedby'),
              await status.getAttribute('id'),
            );
            const initialResponse = page.waitForResponse(
              (response) => response.url() === origin + API,
            );
            initialRead.resolve();
            assert.equal((await initialResponse).status(), 200);
            await status.getByText('질문 상태 취소.', { exact: true }).waitFor();
            assert.equal(
              await status.evaluate((node, original) => node === original, statusNode),
              true,
            );
            const requestsAfterInitialRead = browserMethods.length;
            // Next dev can start the initial effect twice in Strict Mode. Count
            // the manual retries at the gateway after the initial read settles.
            const gatewayRequestsAfterInitialRead = requests.length;
            const initialRequests = requests.slice(started, gatewayRequestsAfterInitialRead);
            assert.ok(initialRequests.length >= 1 && initialRequests.length <= 2);
            for (const initialRequest of initialRequests)
              assert.deepEqual(initialRequest, expectedRead);

            nextStatus = 503;
            replyGate = retryRead.promise;
            await reload.focus();
            await page.keyboard.press('Enter');
            await status.getByText('질문 결과를 다시 불러오는 중…', { exact: true }).waitFor();
            assert.equal(await reload.getAttribute('aria-disabled'), 'true');
            await page.keyboard.press('Enter');
            await page.keyboard.press('Space');
            assert.equal(
              await reload.evaluate((button) => button === document.activeElement),
              true,
            );
            const failedResponse = page.waitForResponse(
              (response) => response.url() === origin + API,
            );
            retryRead.resolve();
            assert.equal((await failedResponse).status(), 503);
            await alert.getByText(unavailable, { exact: true }).waitFor();
            assert.equal(
              await alert.evaluate((node, original) => node === original, alertNode),
              true,
            );
            assert.equal(
              await reload.getAttribute('aria-describedby'),
              await alert.getAttribute('id'),
            );
            assert.equal(
              await reload.evaluate((button) => button === document.activeElement),
              true,
            );
            assert.equal(await reload.getAttribute('aria-disabled'), 'false');
            assert.deepEqual(browserMethods.slice(requestsAfterInitialRead), ['GET']);
            assert.deepEqual(requests.slice(gatewayRequestsAfterInitialRead), [expectedRead]);

            nextStatus = 200;
            nextResult = result;
            replyGate = undefined;
            await page.keyboard.press('Enter');
            await main.getByRole('table', { name: '확인된 일별 순매출' }).waitFor();
            assert.match(await status.textContent(), /질문 상태 완료.*원천 상태 완료/);
            assert.equal(
              await status.evaluate((node, original) => node === original, statusNode),
              true,
            );
            assert.equal(await alert.textContent(), '');
            assert.equal(
              await reload.evaluate((button) => button === document.activeElement),
              true,
            );
            assert.deepEqual(browserMethods.slice(requestsAfterInitialRead), ['GET', 'GET']);
            assert.deepEqual(requests.slice(gatewayRequestsAfterInitialRead), [
              expectedRead,
              expectedRead,
            ]);
            assert.ok(browserMethods.every((method) => method === 'GET'));
            assert.equal(navigations, 1);
          } finally {
            replyGate = undefined;
            openResult.resolve();
            initialRead.resolve();
            retryRead.resolve();
          }
        });
      },
    );

    await t.test(
      '홈에서 연 진행 중 질문을 자동 조회하고 허용된 완료 결과의 링크를 복사한다',
      async () => {
        const started = requests.length;
        nextStatus = 200;
        nextResult = { ...result, status: meta('RUNNING'), source: null };
        let requestsAfterInitialRead;
        const expectedRead = { path: API, method: 'GET', operator: '501' };

        await withPage('MANAGER', async (page) => {
          await page.context().grantPermissions(['clipboard-read', 'clipboard-write'], { origin });
          await page.goto(origin);
          const assistant = page.getByRole('region', { name: 'AI 운영 비서', exact: true });
          const input = assistant.getByRole('textbox', { name: '발급된 질문 ID' });
          await input.fill('0' + ID);
          await input.press('Enter');
          await assistant.getByText('발급된 숫자 형식의 질문 ID를 입력해 주세요.').waitFor();
          assert.equal(page.url(), origin + '/');
          assert.deepEqual(requests.slice(started), []);

          await input.fill(ID);
          await input.press('Enter');
          await page.waitForURL(origin + PAGE);
          const main = page.getByRole('main');
          const reload = main.getByRole('button', { name: '다시 조회', exact: true });
          const copy = main.getByRole('button', { name: '결과 링크 복사', exact: true });
          const copied = main.getByText('결과 링크를 복사했습니다.', { exact: true });
          await main.getByText('실행 중', { exact: true }).waitFor();
          assert.equal(await copy.count(), 0);
          requestsAfterInitialRead = requests.length;
          const initialRequests = requests.slice(started, requestsAfterInitialRead);
          assert.ok(initialRequests.length >= 1 && initialRequests.length <= 2);
          for (const initialRequest of initialRequests)
            assert.deepEqual(initialRequest, expectedRead);

          nextResult = result;
          await main.getByText('기간 순매출', { exact: true }).waitFor();
          assert.deepEqual(requests.slice(requestsAfterInitialRead), [expectedRead]);
          await copy.click();
          await copied.waitFor();
          assert.equal(await page.evaluate(() => navigator.clipboard.readText()), origin + PAGE);

          nextStatus = 403;
          const release = Promise.withResolvers();
          replyGate = release.promise;
          try {
            await reload.click();
            await main.getByText('질문 결과를 다시 불러오는 중…', { exact: true }).waitFor();
            assert.equal(await copy.count(), 0);
            assert.equal(await copied.count(), 0);
          } finally {
            replyGate = undefined;
            release.resolve();
          }
          await main.getByText(forbidden, { exact: true }).waitFor();
          assert.equal(await copy.count(), 0);
          assert.equal(await main.getByText('기간 순매출', { exact: true }).count(), 0);

          nextStatus = 200;
          await reload.click();
          await copy.waitFor();
          assert.equal(await copied.count(), 0);
          await copy.click();
          await copied.waitFor();

          nextStatus = 404;
          await reload.click();
          await main.getByText(notFound, { exact: true }).waitFor();
          assert.equal(await copy.count(), 0);
          assert.equal(await copied.count(), 0);
          assert.equal(await main.getByText('기간 순매출', { exact: true }).count(), 0);
          assert.equal(page.url(), origin + PAGE);
        });

        assert.deepEqual(requests.slice(requestsAfterInitialRead), [
          expectedRead,
          expectedRead,
          expectedRead,
          expectedRead,
        ]);
      },
    );
  },
);

test(
  '두 발급 질문 ID의 전환과 뒤로가기에서 근거와 복사 상태를 격리한다',
  { timeout: 120_000 },
  async (t) => {
    const secondId = '9250000000000011';
    const secondPage = '/assistant/questions/' + secondId;
    const secondApi = '/api/v1/admin' + secondPage;
    function questionResult(questionId, jobId, reportId, amount) {
      const netSales = { amount, currency: 'KRW' };
      return {
        ...result,
        questionId,
        source: {
          ...result.source,
          jobId,
          evidence: {
            ...result.source.evidence,
            reportId,
            periodNetSales: netSales,
            dailyNetSales: [{ date: result.source.startDate, netSales }],
          },
        },
      };
    }

    const secondResult = questionResult(secondId, '9250000000000012', '9250000000000013', 4560);
    const restoredResult = questionResult(ID, '9250000000000022', '9250000000000023', 7890);

    function heldReply() {
      const reached = Promise.withResolvers();
      const release = Promise.withResolvers();
      const responded = Promise.withResolvers();
      return { reached, release, responded };
    }

    const firstSecondRead = heldReply();
    const obsoleteSecondRead = heldReply();
    const restoredFirstRead = heldReply();
    const heldReads = [firstSecondRead, obsoleteSecondRead, restoredFirstRead];
    const replies = new Map([
      [API, [{ body: result }, { body: restoredResult, held: restoredFirstRead }]],
      [
        secondApi,
        [
          { body: secondResult, held: firstSecondRead },
          { body: secondResult, held: obsoleteSecondRead },
        ],
      ],
    ]);
    const requests = [];
    const server = createServer(async (request, response) => {
      if (!isAssistantRequest(request.url)) {
        response.writeHead(404).end();
        return;
      }

      requests.push({ path: request.url, method: request.method });
      const reply =
        request.method === 'GET' && request.headers.authorization === 'Bearer ' + token('MANAGER')
          ? replies.get(request.url)?.shift()
          : undefined;
      if (!reply) {
        response.writeHead(404).end();
        return;
      }

      if (reply.held) {
        reply.held.reached.resolve();
        await reply.held.release.promise;
      }
      response.writeHead(200, {
        'content-type': 'application/json',
        'cache-control': 'no-store',
      });
      response.end(JSON.stringify({ dataHeader: { success: true }, dataBody: reply.body }));
      reply.held?.responded.resolve();
    });
    t.after(() => heldReads.forEach(({ release }) => release.resolve()));

    const { origin, withPage } = await startBrowserFixture(t, server);
    await withPage('MANAGER', async (page) => {
      await page.context().grantPermissions(['clipboard-read', 'clipboard-write'], { origin });
      await page.goto(origin);
      const timeOrigin = await page.evaluate(() => performance.timeOrigin);
      const input = page.getByRole('textbox', { name: '발급된 질문 ID' });
      const main = page.getByRole('main');
      const evidence = main.getByRole('region', { name: '매출 리포트 근거' });
      const table = main.getByRole('table', { name: '확인된 일별 순매출' });
      const copy = main.getByRole('button', { name: '결과 링크 복사', exact: true });
      const copied = main.getByText('결과 링크를 복사했습니다.', { exact: true });

      async function openQuestion(id, path) {
        await input.fill(id);
        await input.press('Enter');
        await page.waitForURL(origin + path);
      }

      async function assertLoadingWithoutPreviousResult() {
        await main.getByText('질문 결과를 불러오는 중…', { exact: true }).waitFor();
        assert.equal(await evidence.count(), 0);
        assert.equal(await copy.count(), 0);
        assert.equal(await copied.count(), 0);
      }

      async function copyCurrentLink(path, amount) {
        await table.getByRole('cell', { name: amount, exact: true }).waitFor();
        assert.equal(await copied.count(), 0);
        await copy.click();
        await copied.waitFor();
        assert.equal(await page.evaluate(() => navigator.clipboard.readText()), origin + path);
      }

      await openQuestion(ID, PAGE);
      await copyCurrentLink(PAGE, '0원');
      await page.getByRole('banner').locator('a[href="/"]').click();
      await page.waitForURL(origin + '/');

      await openQuestion(secondId, secondPage);
      await firstSecondRead.reached.promise;
      await assertLoadingWithoutPreviousResult();
      firstSecondRead.release.resolve();
      await copyCurrentLink(secondPage, '4,560원');
      assert.equal(await evidence.getByText('0원', { exact: true }).count(), 0);

      const [obsoleteRequest] = await Promise.all([
        page.waitForRequest((request) => request.url() === origin + secondApi),
        main.getByRole('button', { name: '다시 조회', exact: true }).click(),
      ]);
      await obsoleteSecondRead.reached.promise;
      const [cancelled] = await Promise.all([
        page.waitForEvent('requestfailed', { predicate: (request) => request === obsoleteRequest }),
        page.goBack(),
      ]);
      await page.waitForURL(origin + '/');
      await page.goBack();
      await page.waitForURL(origin + PAGE);
      assert.equal(await page.evaluate(() => performance.timeOrigin), timeOrigin);
      await restoredFirstRead.reached.promise;
      await assertLoadingWithoutPreviousResult();

      obsoleteSecondRead.release.resolve();
      await obsoleteSecondRead.responded.promise;
      assert.match(cancelled.failure()?.errorText ?? '', /ERR_ABORTED/);
      await assertLoadingWithoutPreviousResult();

      restoredFirstRead.release.resolve();
      await copyCurrentLink(PAGE, '7,890원');
      assert.equal(await evidence.getByText('0원', { exact: true }).count(), 0);
      assert.equal(await evidence.getByText('4,560원', { exact: true }).count(), 0);
    });
    assert.deepEqual(
      requests,
      [API, secondApi, secondApi, API].map((path) => ({ path, method: 'GET' })),
    );
  },
);

test(
  '다른 문서에서 실제 뒤로가기 캐시로 돌아오면 현재 질문의 접근을 다시 확인한다',
  { timeout: 120_000 },
  async (t) => {
    const requests = [];
    const expectedRead = { path: API, method: 'GET', operator: '501' };
    const restoredMoney = { amount: 7890, currency: 'KRW' };
    const restoredResult = {
      ...result,
      source: {
        ...result.source,
        evidence: {
          ...result.source.evidence,
          periodNetSales: restoredMoney,
          dailyNetSales: [{ date: result.source.startDate, netSales: restoredMoney }],
        },
      },
    };
    let reply;
    const server = createServer(async (request, response) => {
      if (request.url === '/away') {
        response.writeHead(200, { 'content-type': 'text/html; charset=utf-8' });
        response.end('<!doctype html><title>별도 합성 문서</title><h1>별도 합성 문서</h1>');
        return;
      }
      if (request.url !== API || request.method !== 'GET') {
        response.writeHead(404).end();
        return;
      }
      const operator =
        request.headers.authorization === 'Bearer ' + token('MANAGER') ? '501' : null;
      requests.push({ path: request.url, method: request.method, operator });
      const { status, data, hold } = reply;
      if (hold) await hold;
      response.writeHead(status, {
        'content-type': 'application/json',
        'cache-control': 'no-store',
      });
      response.end(
        JSON.stringify({
          dataHeader: {
            success: status === 200,
            resultCode: status === 401 ? 'SECURITY_001' : errorCodes[status],
          },
          dataBody: data,
        }),
      );
    });
    const { origin, away, withPage } = await startBrowserFixture(t, server, {
      backForwardCache: true,
    });
    for (const { status, notice, progress } of [
      { status: 200, notice: '7,890원' },
      { status: 403, notice: forbidden },
      { status: 404, notice: notFound },
      { status: 401 },
      { status: 200, notice: '7,890원', progress: true },
    ]) {
      await t.test(
        `캐시 복원 후 ${progress ? '진행 타이머와 ' : ''}${status} 응답을 확인한다`,
        async () => {
          reply = {
            status: 200,
            data: progress ? { ...result, status: meta('RUNNING'), source: null } : result,
          };
          await withPage('MANAGER', async (page) => {
            const reasons = [];
            const cdp = await page.context().newCDPSession(page);
            await cdp.send('Page.enable');
            cdp.on('Page.backForwardCacheNotUsed', ({ notRestoredExplanations }) =>
              reasons.push(...notRestoredExplanations.map(({ reason }) => reason)),
            );
            await page.addInitScript(() => {
              window.questionPageShows = [];
              window.addEventListener('pageshow', ({ persisted }) => {
                window.questionPageShows.push({
                  persisted,
                  evidence: document.getElementById('assistant-source-heading') !== null,
                  copy: Array.from(document.querySelectorAll('button')).some(
                    (button) => button.textContent === '결과 링크 복사',
                  ),
                });
              });
            });
            const [initialResponse] = await Promise.all([
              page.waitForResponse((item) => item.url() === origin + API),
              page.goto(origin + PAGE),
            ]);
            assert.equal(initialResponse.status(), 200);
            await page.getByRole('heading', { name: heading }).waitFor();
            const timeOrigin = await page.evaluate(() => performance.timeOrigin);
            const main = page.getByRole('main');
            const evidence = main.getByRole('region', { name: '매출 리포트 근거' });
            const copy = main.getByRole('button', { name: '결과 링크 복사', exact: true });
            if (progress) {
              await main.getByText('실행 중', { exact: true }).waitFor();
            } else {
              await copy.waitFor();
              await evidence.getByRole('cell', { name: '0원', exact: true }).waitFor();
            }
            await page.goto(away);
            await page.getByRole('heading', { name: '별도 합성 문서' }).waitFor();
            const requestsBeforeBack = requests.length;
            const resume = Promise.withResolvers();
            reply = { status, data: status === 200 ? restoredResult : null, hold: resume.promise };
            try {
              await page.goBack({ waitUntil: 'commit' });
              await page.waitForFunction(
                (initialTimeOrigin) =>
                  window.questionPageShows.length >=
                  (performance.timeOrigin === initialTimeOrigin ? 2 : 1),
                timeOrigin,
              );
              const show = await page.evaluate(() => window.questionPageShows.at(-1));
              assert.equal(show.persisted, true, `Chromium BFCache 미복원: ${reasons.join(', ')}`);
              assert.deepEqual(show, { persisted: true, evidence: false, copy: false });
              await main.getByText('질문 결과를 불러오는 중…', { exact: true }).waitFor();
              assert.equal(await evidence.count(), 0);
              assert.equal(await copy.count(), 0);
              const response = page.waitForResponse((item) => item.url() === origin + API);
              if (progress) await delay(3_200);
              resume.resolve();
              const restoredRead = await response;
              assert.equal(restoredRead.status(), status);
              assert.match(restoredRead.headers()['cache-control'], /no-store/);
              if (status === 200) {
                await evidence.getByRole('cell', { name: notice, exact: true }).waitFor();
                assert.equal(await evidence.getByText('0원', { exact: true }).count(), 0);
                await copy.waitFor();
              } else {
                if (status === 401) {
                  await page.waitForURL((url) => url.pathname === '/login', {
                    waitUntil: 'commit',
                  });
                  assert.equal(new URL(page.url()).searchParams.get('next'), PAGE);
                } else {
                  await main.getByText(notice, { exact: true }).waitFor();
                }
                assert.equal(await evidence.count(), 0);
                assert.equal(await copy.count(), 0);
              }
              assert.deepEqual(requests.slice(requestsBeforeBack), [expectedRead]);
            } finally {
              resume.resolve();
            }
          });
        },
      );
    }
  },
);

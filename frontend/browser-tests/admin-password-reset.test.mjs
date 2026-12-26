// frontend/ 에서 GATEWAY_URL=http://127.0.0.1:1 pnpm --filter @cf/admin build 후 실행한다. 메일은 보내지 않고 가짜 게이트웨이만 쓴다.
// NODE_PATH=/path/to/node_modules CHROMIUM_PATH=/usr/bin/chromium node --test browser-tests/admin-password-reset.test.mjs

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createServer, request as httpRequest } from 'node:http';
import { createRequire } from 'node:module';
import { createServer as createProbe } from 'node:net';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';

const { chromium } = createRequire(import.meta.url)('playwright-core');

const RESET_PAGE = '/password-reset';
const RESET_API = '/api/v1/auth/admin/password-reset';
const LOGIN_AFTER_RESET = '/login?reason=password-reset';
const PASSWORD = 'FixturePassword1914';
const SPENT = /^이 재설정 링크는 쓸 수 없습니다\./;
const DONE = '비밀번호를 새로 정했습니다. 새 비밀번호로 로그인해 주세요.';
// 서버 토큰과 같은 모양(43자)의 뻔한 값. 시나리오마다 다른 글자를 써 서로 섞이지 않게 한다
const fakeToken = (letter) => letter.repeat(43);
const SPENT_TOKENS = [fakeToken('S'), fakeToken('X')];
const LIVE_TOKENS = [...'ABCDEF'].map(fakeToken);
const SECRETS = [...SPENT_TOKENS, ...LIVE_TOKENS, PASSWORD];
const holdsSecret = (value) => SECRETS.some((secret) => value.includes(secret));

async function readBody(stream) {
  const chunks = [];
  for await (const chunk of stream) chunks.push(chunk);
  return Buffer.concat(chunks);
}

async function listen(t, handler) {
  const server = createServer(handler);
  server.listen(0, 'localhost');
  await once(server, 'listening');
  t.after(async () => {
    const closed = once(server, 'close');
    server.close();
    server.closeAllConnections();
    await closed;
  });
  return `http://localhost:${server.address().port}`;
}

/** 재설정 API 만 아는 게이트웨이. 받은 요청을 모두 남긴다 */
async function startGateway(t) {
  const received = [];
  const origin = await listen(t, async (request, response) => {
    const { method, url, headers } = request;
    const body = String(await readBody(request));
    received.push({ method, url, headers: JSON.stringify(headers), body });
    const known = method === 'POST' && url === RESET_API;
    const live = known && LIVE_TOKENS.includes(JSON.parse(body).token);
    response.writeHead(live ? 200 : known ? 400 : 404, { 'content-type': 'application/json' });
    response.end(
      JSON.stringify({
        dataHeader: {
          success: live,
          resultCode: live ? null : known ? 'AUTH_061' : 'FIXTURE_NOT_FOUND',
          resultMessage: live ? null : 'fixture',
          fieldErrors: null,
        },
        dataBody: null,
      }),
    );
  });
  return { origin, received };
}

/** 어드민 standalone 을 띄우고 앞에 기록용 중계를 둔다 — 브라우저가 실제로 서버에 보낸 URL · 헤더 · 본문을 본다 */
async function startAdmin(t, gatewayOrigin) {
  const runtime = await mkdtemp(join(tmpdir(), 'cf-admin-password-reset-'));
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

  // standalone 서버는 PORT=0 을 기본 포트로 본다
  const probe = createProbe();
  probe.listen(0, 'localhost');
  await once(probe, 'listening');
  const { port } = probe.address();
  await new Promise((resolve) => probe.close(resolve));

  const ready = Promise.withResolvers();
  child = spawn(process.execPath, ['server.js'], {
    cwd,
    env: {
      HOSTNAME: 'localhost',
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
      logs += chunk;
      if (logs.includes('Ready in')) ready.resolve();
    });
  }
  await Promise.race([
    ready.promise,
    delay(30_000, null, { ref: false }).then(() => assert.fail(`Next startup timed out\n${logs}`)),
  ]);

  const received = [];
  const origin = await listen(t, async (request, response) => {
    const { method, url, headers } = request;
    const body = await readBody(request);
    received.push({ method, url, headers: JSON.stringify(headers), body: String(body) });
    const upstream = httpRequest(
      { host: 'localhost', port, method, path: url, headers },
      (answer) => {
        response.writeHead(answer.statusCode, answer.headers);
        answer.pipe(response);
      },
    );
    // 화면을 떠나며 끊긴 요청
    upstream.once('error', () => response.destroy());
    upstream.end(body);
  });
  return { origin, received, logs: () => logs };
}

const passwordField = (page) => page.getByLabel('새 비밀번호', { exact: true });
const spentNotice = (page) => page.getByRole('main').getByRole('alert').filter({ hasText: SPENT });

async function submitPassword(page) {
  await passwordField(page).fill(PASSWORD);
  await page.getByLabel('새 비밀번호 확인', { exact: true }).fill(PASSWORD);
  await page.getByRole('button', { name: '새 비밀번호 정하기', exact: true }).click();
}

const writeCount = (page) => page.evaluate(() => window.__written.length);

/** 라우터 이동 · 새로 그리기를 일으키고, 응답이 끝나고 라우터가 주소를 다시 쓴 것까지 본다 */
async function refreshRouter(page) {
  const before = await writeCount(page);
  const [response] = await Promise.all([
    page.waitForResponse((item) => {
      const headers = item.request().headers();
      return headers.rsc === '1' && !headers['next-router-prefetch'];
    }),
    page.evaluate(() => window.next.router.refresh()),
  ]);
  await response.finished();
  await page.waitForFunction((count) => window.__written.length > count, before);
}

/** 지금 주소 · 기록 · 저장소 · 문서와, 이 문서에서 스크립트가 쓴 주소 어디에도 토큰과 비밀번호가 없다 */
async function expectNoTrace(page) {
  const seen = await page.evaluate(() =>
    JSON.stringify([
      location.href,
      document.referrer,
      history.state,
      window.__written,
      window.__cfResetHash ?? null,
      Object.entries(localStorage),
      Object.entries(sessionStorage),
      document.cookie,
      window.navigation.entries().map((entry) => [entry.url, entry.getState()]),
      document.documentElement.outerHTML,
    ]),
  );
  assert.ok(!holdsSecret(seen), 'Secret stayed in the page');
  assert.equal(new URL(page.url()).hash, '');
}

test('운영자 비밀번호 재설정 링크', { timeout: 60_000, concurrency: true }, async (t) => {
  const gateway = await startGateway(t);
  const admin = await startAdmin(t, gateway.origin);
  const { origin } = admin;
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE localhost'],
  });
  t.after(() => browser.close());

  const mailLink = (token) => `${origin}${RESET_PAGE}#token=${token}`;
  const sentTokens = () =>
    gateway.received.filter(({ url }) => url === RESET_API).map(({ body }) => JSON.parse(body));

  /** 시나리오마다 따로 쓰는 브라우저 context. 화면이 history 에 쓴 값을 모두 모은다 */
  const scenario = (name, run) =>
    t.test(name, async (subtest) => {
      const context = await browser.newContext({ serviceWorkers: 'block' });
      subtest.after(() => context.close());
      const page = await context.newPage();
      page.setDefaultTimeout(10_000);
      const problems = [];
      page.on('pageerror', (error) => problems.push(String(error)));
      page.on('console', (message) => {
        if (holdsSecret(message.text())) problems.push('Secret in the console');
      });
      await page.addInitScript(() => {
        window.__written = [];
        for (const method of ['pushState', 'replaceState']) {
          const original = History.prototype[method];
          History.prototype[method] = function (state, unused, url) {
            window.__written.push([url === undefined ? null : String(url), state]);
            return original.call(this, state, unused, url);
          };
        }
      });
      await run(page);
      assert.deepEqual(problems, []);
    });

  await Promise.all([
    scenario('새로 그리기 · 화면 이동 · 새로 고침에도 주소에 되살아나지 않는다', async (page) => {
      await page.goto(mailLink(LIVE_TOKENS[0]));
      await passwordField(page).waitFor();
      await expectNoTrace(page);

      await refreshRouter(page);
      await expectNoTrace(page);
      // 메모리의 토큰은 남아 폼을 그대로 쓰고, 기록 항목은 라우터의 것이다
      assert.equal(await passwordField(page).count(), 1);
      assert.equal(await page.evaluate(() => history.state?.__NA), true);

      const before = await writeCount(page);
      await page.evaluate((path) => window.next.router.push(path), RESET_PAGE);
      await page.waitForFunction((count) => window.__written.length > count, before);
      await expectNoTrace(page);

      await page.evaluate(() => window.next.router.push('/login'));
      await page.waitForURL(`${origin}/login`);
      await page.getByRole('button', { name: '로그인', exact: true }).waitFor();
      await expectNoTrace(page);
      await page.goBack();
      await spentNotice(page).waitFor();
      await refreshRouter(page);
      await expectNoTrace(page);

      await page.reload();
      await spentNotice(page).waitFor();
      await expectNoTrace(page);
    }),

    scenario('새 문서로 떠났다가 뒤로 와도 되살아나지 않는다', async (page) => {
      await page.goto(mailLink(LIVE_TOKENS[1]));
      await passwordField(page).waitFor();
      await page.goto(`${origin}/login`);
      await page.goBack();
      // 화면이 주소를 읽은 뒤에만 나오는 것을 기다린다(제목은 서버 HTML 에 이미 있다). bfcache 면 폼, 새 문서면 안내다
      await passwordField(page).or(spentNotice(page)).first().waitFor();
      await refreshRouter(page);
      await expectNoTrace(page);
    }),

    scenario('메일 도구가 고쳐 쓴 링크도 주소에 남기지 않는다', async (page) => {
      await page.goto(mailLink(LIVE_TOKENS[1]).replace('#token=', '#token%3D'));
      await spentNotice(page).waitFor();
      await refreshRouter(page);
      await expectNoTrace(page);
    }),

    scenario('이른 스크립트가 돌지 못해도 되살아나지 않는다', async (page) => {
      let stripped = false;
      await page.route(`**${RESET_PAGE}`, async (route) => {
        const response = await route.fetch();
        const html = await response.text();
        const body = html.replace(/<script>[^<]*__cfResetHash[^<]*<\/script>/, '<script></script>');
        stripped = body !== html;
        await route.fulfill({ response, body });
      });
      await page.goto(mailLink(LIVE_TOKENS[2]));
      await passwordField(page).waitFor();
      // 스크립트가 없으면 라우터가 시작하며 토큰이 있는 주소를 한 번 쓴다. 화면이 지운 뒤부터 본다
      await page.evaluate(() => {
        window.__written.length = 0;
      });
      await refreshRouter(page);
      await expectNoTrace(page);
      assert.equal(stripped, true);
    }),

    scenario('쓸 수 없는 링크 뒤 같은 탭에서 새 링크를 열면 새 토큰으로 정한다', async (page) => {
      let documents = 0;
      page.on('request', (request) => {
        if (request.isNavigationRequest()) documents += 1;
      });
      const openInSameTab = (token) =>
        page.evaluate((hash) => {
          location.hash = hash;
        }, `token=${token}`);

      await page.goto(mailLink(SPENT_TOKENS[0]));
      await submitPassword(page);
      await spentNotice(page).waitFor();

      await openInSameTab(LIVE_TOKENS[3]);
      await passwordField(page).waitFor();
      await expectNoTrace(page);
      await refreshRouter(page);
      await expectNoTrace(page);

      // 잘린 링크면 쓸 수 없다고 알리고, 앞 링크의 토큰도 버린다
      await openInSameTab('cut-off');
      await spentNotice(page).waitFor();
      assert.equal(new URL(page.url()).hash, '');

      await openInSameTab(LIVE_TOKENS[4]);
      await submitPassword(page);
      await page.waitForURL(origin + LOGIN_AFTER_RESET);
      await page.getByText(DONE, { exact: true }).waitFor();
      await expectNoTrace(page);
      assert.equal(documents, 1);
    }),

    scenario('성공하면 로그인 화면으로 간다', async (page) => {
      await page.goto(mailLink(LIVE_TOKENS[5]));
      await submitPassword(page);
      await page.waitForURL(origin + LOGIN_AFTER_RESET);
      await page.getByText(DONE, { exact: true }).waitFor();
      await expectNoTrace(page);
    }),

    scenario('만료된 링크는 안내와 로그인 링크를 보인다', async (page) => {
      await page.goto(mailLink(SPENT_TOKENS[1]));
      await submitPassword(page);
      await spentNotice(page).waitFor();
      assert.equal(await page.locator('form').count(), 0);
      await expectNoTrace(page);
      await page.getByRole('link', { name: '로그인 화면으로', exact: true }).click();
      await page.waitForURL(`${origin}/login`);
      await expectNoTrace(page);
    }),
  ]);

  // 토큰은 재설정 요청의 본문으로만 나간다. 주소 · Referer 를 비롯한 헤더 · 서버 로그에는 없다
  for (const { method, url, headers, body } of [...admin.received, ...gateway.received]) {
    assert.ok(!holdsSecret(url + headers), `Secret in the URL or headers of ${url.split('?')[0]}`);
    if (method !== 'POST' || url !== RESET_API) assert.ok(!holdsSecret(body));
  }
  assert.ok(!holdsSecret(admin.logs()), 'Secret in the server log');
  assert.deepEqual(
    sentTokens().sort((a, b) => a.token.localeCompare(b.token)),
    [LIVE_TOKENS[4], LIVE_TOKENS[5], ...SPENT_TOKENS].map((token) => ({
      token,
      newPassword: PASSWORD,
    })),
  );
});
